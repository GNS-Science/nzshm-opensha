package nz.cri.gns.NZSHM22.opensha.ruptures.experimental;

import com.google.common.base.Preconditions;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.opensha.sha.earthquake.faultSysSolution.FaultSystemRupSet;
import org.opensha.sha.earthquake.faultSysSolution.modules.AveSlipModule;
import org.opensha.sha.earthquake.faultSysSolution.modules.RuptureSubSetMappings;

/**
 * Thins a subduction rupture set (col/row grid sections) by slip-misfit equivalence.
 *
 * <p>Load vector of rupture r for target set t: v_r[s] = aveSlip(r) / max(t[s], floor) on r's
 * sections, 0 elsewhere. That is r's contribution per unit rate to the normalised slip-rate misfit.
 * Optionally smoothed with a box mean over +-smoothCols / +-smoothRows grid cells (existing cells
 * only), so that small shifts in regions with smooth slip rates count less, while extra load on
 * low-target sections still counts.
 *
 * <p>Distance d(r, k) = |v_r - v_k|_1 / |v_r|_1, maximum over all target sets. Kept rupture k can
 * stand in for r if both are in the same magnitude bin and d(r, k) <= eps.
 *
 * <p>Greedy cover per magnitude bin: keep the rupture that stands in for the most not-yet-covered
 * ruptures (ties: lowest index), until every rupture is covered.
 */
public class ThinningMisfitEquivalence {

    final FaultSystemRupSet rupSet;
    final List<double[]> targets;
    final int nSect;
    final int nCols, nRows;
    final int[] sectCol, sectRow;
    final int[][] cellSect; // [row][col] -> section id or -1
    final AveSlipModule aveSlip;

    public double floor = 0.5e-3; // m/yr
    public double eps = 0.5;
    public int smoothCols = 0;
    public int smoothRows = 0;
    public double binWidth = 0.1;

    /** kept rupture indices per bin, filled by thin() */
    public final Map<Integer, List<Integer>> keptPerBin = new TreeMap<>();

    public final Map<Integer, Integer> sizePerBin = new TreeMap<>();

    public ThinningMisfitEquivalence(FaultSystemRupSet rupSet, List<double[]> targets) {
        this.rupSet = rupSet;
        this.targets = targets;
        nSect = rupSet.getNumSections();
        aveSlip = rupSet.requireModule(AveSlipModule.class);
        for (double[] t : targets) {
            Preconditions.checkArgument(t.length == nSect, "target length != section count");
        }
        sectCol = new int[nSect];
        sectRow = new int[nSect];
        int maxCol = 0, maxRow = 0;
        for (int s = 0; s < nSect; s++) {
            Matcher m =
                    ThinningSubduction.Extent.ROW_COL_PATTERN.matcher(
                            rupSet.getFaultSectionData(s).getSectionName());
            Preconditions.checkState(m.find(), "no col/row in section name");
            sectCol[s] = Integer.parseInt(m.group(1));
            sectRow[s] = Integer.parseInt(m.group(2));
            maxCol = Math.max(maxCol, sectCol[s]);
            maxRow = Math.max(maxRow, sectRow[s]);
        }
        nCols = maxCol + 1;
        nRows = maxRow + 1;
        cellSect = new int[nRows][nCols];
        for (int[] row : cellSect) Arrays.fill(row, -1);
        for (int s = 0; s < nSect; s++) {
            Preconditions.checkState(cellSect[sectRow[s]][sectCol[s]] == -1, "duplicate cell");
            cellSect[sectRow[s]][sectCol[s]] = s;
        }
    }

    public int magBin(int r) {
        return (int) Math.floor(rupSet.getMagForRup(r) / binWidth + 1e-6);
    }

    /** Bounding box {c0, c1, r0, r1}; checks the rupture is all existing cells in its box. */
    int[] box(int r) {
        List<Integer> secs = rupSet.getSectionsIndicesForRup(r);
        int c0 = Integer.MAX_VALUE, c1 = -1, r0 = Integer.MAX_VALUE, r1 = -1;
        for (int s : secs) {
            c0 = Math.min(c0, sectCol[s]);
            c1 = Math.max(c1, sectCol[s]);
            r0 = Math.min(r0, sectRow[s]);
            r1 = Math.max(r1, sectRow[s]);
        }
        int n = 0;
        for (int row = r0; row <= r1; row++)
            for (int col = c0; col <= c1; col++) if (cellSect[row][col] >= 0) n++;
        Preconditions.checkState(n == secs.size(), "rupture " + r + " is not a rectangle");
        return new int[] {c0, c1, r0, r1};
    }

    /** Loads of one rupture: per target set a dense grid vector, its support box and L1 norm. */
    class Load {
        final int index;
        final int c0, c1, r0, r1; // support box (rupture box expanded by smoothing)
        final float[][] v; // [target][row * nCols + col]
        final double[] norm;

        Load(int index) {
            this.index = index;
            int[] b = box(index);
            c0 = Math.max(0, b[0] - smoothCols);
            c1 = Math.min(nCols - 1, b[1] + smoothCols);
            r0 = Math.max(0, b[2] - smoothRows);
            r1 = Math.min(nRows - 1, b[3] + smoothRows);
            double slip = aveSlip.getAveSlip(index);
            v = new float[targets.size()][nRows * nCols];
            norm = new double[targets.size()];
            double[] raw = new double[nRows * nCols];
            for (int t = 0; t < targets.size(); t++) {
                double[] target = targets.get(t);
                Arrays.fill(raw, 0);
                for (int s : rupSet.getSectionsIndicesForRup(index)) {
                    raw[sectRow[s] * nCols + sectCol[s]] = slip / Math.max(target[s], floor);
                }
                for (int row = r0; row <= r1; row++) {
                    for (int col = c0; col <= c1; col++) {
                        if (cellSect[row][col] < 0) continue;
                        double sum = 0;
                        int n = 0;
                        for (int rr = Math.max(0, row - smoothRows);
                                rr <= Math.min(nRows - 1, row + smoothRows);
                                rr++) {
                            for (int cc = Math.max(0, col - smoothCols);
                                    cc <= Math.min(nCols - 1, col + smoothCols);
                                    cc++) {
                                if (cellSect[rr][cc] < 0) continue;
                                sum += raw[rr * nCols + cc];
                                n++;
                            }
                        }
                        float value = (float) (sum / n);
                        v[t][row * nCols + col] = value;
                        norm[t] += value;
                    }
                }
            }
        }
    }

    /** true if k can stand in for r: d(r, k) <= eps for every target set. */
    boolean covers(Load r, Load k) {
        int c0 = Math.max(r.c0, k.c0), c1 = Math.min(r.c1, k.c1);
        int r0 = Math.max(r.r0, k.r0), r1 = Math.min(r.r1, k.r1);
        boolean overlap = c0 <= c1 && r0 <= r1;
        for (int t = 0; t < targets.size(); t++) {
            double limit = eps * r.norm[t];
            if (!overlap) {
                if (r.norm[t] + k.norm[t] > limit) return false;
                continue;
            }
            // |a - b|_1 = |a|_1 + |b|_1 - sum over overlap of (a + b - |a - b|) = ... - 2 sum
            // min(a, b)
            double common = 0;
            float[] a = r.v[t], b = k.v[t];
            for (int row = r0; row <= r1; row++) {
                int base = row * nCols;
                for (int col = c0; col <= c1; col++) {
                    common += Math.min(a[base + col], b[base + col]);
                }
            }
            if (r.norm[t] + k.norm[t] - 2 * common > limit) return false;
        }
        return true;
    }

    /** Runs the greedy cover per magnitude bin; returns kept rupture indices, sorted. */
    public List<Integer> thin() {
        Map<Integer, List<Integer>> bins = new TreeMap<>();
        for (int r = 0; r < rupSet.getNumRuptures(); r++) {
            bins.computeIfAbsent(magBin(r), k -> new ArrayList<>()).add(r);
        }
        keptPerBin.clear();
        sizePerBin.clear();
        List<Integer> kept = new ArrayList<>();
        for (Map.Entry<Integer, List<Integer>> bin : bins.entrySet()) {
            List<Integer> chosen = coverGreedy(bin.getValue());
            keptPerBin.put(bin.getKey(), chosen);
            sizePerBin.put(bin.getKey(), bin.getValue().size());
            kept.addAll(chosen);
        }
        Collections.sort(kept);
        return kept;
    }

    List<Integer> coverGreedy(List<Integer> ruptures) {
        int n = ruptures.size();
        Load[] loads = ruptures.parallelStream().map(Load::new).toArray(Load[]::new);
        // coveredBy[i] = {k : k stands in for i}; standsFor[k] = {i : k stands in for i}
        BitSet[] coveredBy = new BitSet[n];
        IntStream.range(0, n)
                .parallel()
                .forEach(
                        i -> {
                            BitSet bits = new BitSet(n);
                            for (int k = 0; k < n; k++) {
                                if (i == k || covers(loads[i], loads[k])) bits.set(k);
                            }
                            coveredBy[i] = bits;
                        });
        BitSet[] standsFor = new BitSet[n];
        for (int k = 0; k < n; k++) standsFor[k] = new BitSet(n);
        for (int i = 0; i < n; i++) {
            final int fi = i;
            coveredBy[i].stream().forEach(k -> standsFor[k].set(fi));
        }
        int[] count = new int[n];
        for (int k = 0; k < n; k++) count[k] = standsFor[k].cardinality();
        BitSet uncovered = new BitSet(n);
        uncovered.set(0, n);
        List<Integer> chosen = new ArrayList<>();
        while (!uncovered.isEmpty()) {
            int best = 0; // ruptures are in index order, so ties go to the lowest index
            for (int k = 1; k < n; k++) if (count[k] > count[best]) best = k;
            chosen.add(ruptures.get(best));
            BitSet newly = (BitSet) standsFor[best].clone();
            newly.and(uncovered);
            uncovered.andNot(newly);
            newly.stream().forEach(i -> coveredBy[i].stream().forEach(k -> count[k]--));
        }
        return chosen;
    }

    /**
     * Section x magnitude-bin coverage: pairs (section, bin) that some rupture of the full set
     * touches but no kept rupture does.
     */
    public List<int[]> coverageGaps(Collection<Integer> kept) {
        Set<Long> full = new HashSet<>(), thinned = new HashSet<>();
        Set<Integer> keptSet = new HashSet<>(kept);
        for (int r = 0; r < rupSet.getNumRuptures(); r++) {
            int bin = magBin(r);
            for (int s : rupSet.getSectionsIndicesForRup(r)) {
                long key = ((long) s << 32) | bin;
                full.add(key);
                if (keptSet.contains(r)) thinned.add(key);
            }
        }
        List<int[]> gaps = new ArrayList<>();
        for (long key : full) {
            if (!thinned.contains(key)) gaps.add(new int[] {(int) (key >> 32), (int) key});
        }
        gaps.sort(Comparator.<int[]>comparingInt(g -> g[1]).thenComparingInt(g -> g[0]));
        return gaps;
    }

    /**
     * Reads slip-rate targets (m/yr) from ruptures/sect_slip_rates.csv in a rupset/solution zip.
     */
    public static double[] readTargets(File zip) throws IOException {
        try (ZipFile z = new ZipFile(zip)) {
            ZipEntry e = z.getEntry("ruptures/sect_slip_rates.csv");
            Preconditions.checkState(e != null, "no sect_slip_rates.csv in " + zip);
            List<Double> values = new ArrayList<>();
            try (BufferedReader in =
                    new BufferedReader(
                            new InputStreamReader(z.getInputStream(e), StandardCharsets.UTF_8))) {
                in.readLine();
                String line;
                while ((line = in.readLine()) != null) {
                    String[] f = line.split(",");
                    Preconditions.checkState(Integer.parseInt(f[0]) == values.size());
                    values.add(Double.parseDouble(f[1]));
                }
            }
            return values.stream().mapToDouble(Double::doubleValue).toArray();
        }
    }

    /**
     * Usage: ThinningMisfitEquivalence rupSetZip outPrefix eps smoothCols smoothRows targetZip...
     *
     * <p>rupSetZip: rupture set (or solution) with the magnitudes and average slips used by the
     * inversion. Writes outPrefix.txt (kept ids; original ids if the rupset has
     * RuptureSubSetMappings), outPrefix-bins.csv (per bin: ruptures, kept) and outPrefix-gaps.csv
     * (section x bin pairs lost).
     */
    public static void main(String[] args) throws IOException {
        if (args.length < 6) {
            System.err.println(
                    "usage: rupSetZip outPrefix eps smoothCols smoothRows targetZip [targetZip ...]");
            System.exit(1);
        }
        long t0 = System.currentTimeMillis();
        FaultSystemRupSet rupSet = FaultSystemRupSet.load(new File(args[0]));
        List<double[]> targets = new ArrayList<>();
        for (int i = 5; i < args.length; i++) targets.add(readTargets(new File(args[i])));
        ThinningMisfitEquivalence thinning = new ThinningMisfitEquivalence(rupSet, targets);
        thinning.eps = Double.parseDouble(args[2]);
        thinning.smoothCols = Integer.parseInt(args[3]);
        thinning.smoothRows = Integer.parseInt(args[4]);
        List<Integer> kept = thinning.thin();
        RuptureSubSetMappings mappings = rupSet.getModule(RuptureSubSetMappings.class);
        List<Integer> out = new ArrayList<>();
        for (int r : kept) out.add(mappings == null ? r : mappings.getOrigRupID(r));
        Collections.sort(out);
        String prefix = args[1];
        try (PrintWriter w = new PrintWriter(prefix + ".txt")) {
            out.forEach(w::println);
        }
        List<int[]> gaps = thinning.coverageGaps(kept);
        try (PrintWriter w = new PrintWriter(prefix + "-bins.csv")) {
            w.println("bin,ruptures,kept,gaps");
            for (int bin : thinning.keptPerBin.keySet()) {
                long g = gaps.stream().filter(x -> x[1] == bin).count();
                w.printf(
                        "%.1f,%d,%d,%d%n",
                        bin * thinning.binWidth,
                        thinning.sizePerBin.get(bin),
                        thinning.keptPerBin.get(bin).size(),
                        g);
            }
        }
        try (PrintWriter w = new PrintWriter(prefix + "-gaps.csv")) {
            w.println("section,col,row,bin");
            for (int[] g : gaps)
                w.printf(
                        "%d,%d,%d,%.1f%n",
                        g[0],
                        thinning.sectCol[g[0]],
                        thinning.sectRow[g[0]],
                        g[1] * thinning.binWidth);
        }
        System.out.printf(
                "eps %s smooth %d x %d: %d of %d ruptures kept, %d section x bin gaps, %.1f s%n",
                args[2],
                thinning.smoothCols,
                thinning.smoothRows,
                kept.size(),
                rupSet.getNumRuptures(),
                gaps.size(),
                (System.currentTimeMillis() - t0) / 1000.0);
    }
}
