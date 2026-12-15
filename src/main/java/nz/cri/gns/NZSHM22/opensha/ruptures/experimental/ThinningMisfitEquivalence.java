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
 * stand in for r if both are in the same group and d(r, k) <= eps.
 *
 * <p>Groups ({@link GroupType}):
 *
 * <ul>
 *   <li>MAG_BIN: magnitude bins of width {@code groupStep} (default 0.1).
 *   <li>SECTION_COUNT: one group per rupture size (number of sections). {@code groupStep} n keeps
 *       every n-th available size, starting at the smallest: 1 = every size, 2 = skip one available
 *       size between kept sizes. Ruptures of skipped sizes are dropped.
 * </ul>
 *
 * <p>Greedy cover per group: keep the rupture that stands in for the most not-yet-covered ruptures
 * (ties: lowest index), until every rupture in the group is covered.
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

    public enum GroupType {
        MAG_BIN,
        SECTION_COUNT
    }

    public GroupType groupType = GroupType.MAG_BIN;

    /** MAG_BIN: bin width in magnitude units. SECTION_COUNT: keep every n-th available size. */
    public double groupStep = 0.1;

    /** groups used by the last thin(): key -> rupture indices (index order) */
    public Map<Integer, List<Integer>> groups = new TreeMap<>();

    /** kept rupture indices per group, filled by thin() */
    public final Map<Integer, List<Integer>> keptPerGroup = new TreeMap<>();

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

    /** Ruptures grouped by magnitude bin of the given width; key = floor(mag / width). */
    public Map<Integer, List<Integer>> magBinGroups(double width) {
        Preconditions.checkArgument(width > 0, "bin width must be > 0");
        Map<Integer, List<Integer>> result = new TreeMap<>();
        for (int r = 0; r < rupSet.getNumRuptures(); r++) {
            int key = (int) Math.floor(rupSet.getMagForRup(r) / width + 1e-6);
            result.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }
        return result;
    }

    /**
     * Ruptures grouped by section count; key = section count. Keeps every step-th available size
     * (sorted ascending, starting with the smallest); ruptures of other sizes are left out.
     */
    public Map<Integer, List<Integer>> sectionCountGroups(int step) {
        Preconditions.checkArgument(step >= 1, "size step must be >= 1");
        Map<Integer, List<Integer>> bySize = new TreeMap<>();
        for (int r = 0; r < rupSet.getNumRuptures(); r++) {
            bySize.computeIfAbsent(
                            rupSet.getSectionsIndicesForRup(r).size(), k -> new ArrayList<>())
                    .add(r);
        }
        Map<Integer, List<Integer>> result = new TreeMap<>();
        int i = 0;
        for (Map.Entry<Integer, List<Integer>> e : bySize.entrySet()) {
            if (i++ % step == 0) result.put(e.getKey(), e.getValue());
        }
        return result;
    }

    /** Groups for the configured groupType and groupStep. */
    public Map<Integer, List<Integer>> makeGroups() {
        switch (groupType) {
            case MAG_BIN:
                return magBinGroups(groupStep);
            case SECTION_COUNT:
                Preconditions.checkArgument(
                        groupStep == Math.rint(groupStep), "size step must be an integer");
                return sectionCountGroups((int) groupStep);
            default:
                throw new IllegalStateException();
        }
    }

    /** Human-readable group label: lower bin edge (MAG_BIN) or section count. */
    public String groupLabel(int key) {
        if (groupType == GroupType.SECTION_COUNT) return Integer.toString(key);
        return magLabel(key, groupStep);
    }

    static String magLabel(int key, double width) {
        int decimals = Math.max(1, (int) Math.ceil(-Math.log10(width) - 1e-9));
        return String.format("%." + decimals + "f", key * width);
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

    /** Runs the greedy cover per group; returns kept rupture indices, sorted. */
    public List<Integer> thin() {
        groups = makeGroups();
        keptPerGroup.clear();
        List<Integer> kept = new ArrayList<>();
        for (Map.Entry<Integer, List<Integer>> group : groups.entrySet()) {
            List<Integer> chosen = coverGreedy(group.getValue());
            keptPerGroup.put(group.getKey(), chosen);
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
     * Section x group coverage: pairs {section, group key} that some rupture of the group touches
     * but no kept rupture of the group does. Sorted by group, then section.
     */
    public List<int[]> coverageGaps(Collection<Integer> kept, Map<Integer, List<Integer>> groups) {
        Set<Long> full = new HashSet<>(), thinned = new HashSet<>();
        Set<Integer> keptSet = new HashSet<>(kept);
        for (Map.Entry<Integer, List<Integer>> group : groups.entrySet()) {
            for (int r : group.getValue()) {
                for (int s : rupSet.getSectionsIndicesForRup(r)) {
                    long key = ((long) s << 32) | (group.getKey() & 0xffffffffL);
                    full.add(key);
                    if (keptSet.contains(r)) thinned.add(key);
                }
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
     * Usage: ThinningMisfitEquivalence rupSetZip outPrefix eps smoothCols smoothRows groupType
     * groupStep targetZip...
     *
     * <p>rupSetZip: rupture set (or solution) with the magnitudes and average slips used by the
     * inversion. groupType: MAG_BIN (groupStep = bin width, e.g. 0.1) or SECTION_COUNT (groupStep =
     * keep every n-th available size). Writes outPrefix.txt (kept ids; original ids if the rupset
     * has RuptureSubSetMappings), outPrefix-groups.csv (per group: ruptures, kept, section gaps)
     * and outPrefix-gaps.csv (section x group pairs lost). Also prints section x 0.1 magnitude-bin
     * gaps against the whole rupset, to compare groupings.
     */
    public static void main(String[] args) throws IOException {
        if (args.length < 8) {
            System.err.println(
                    "usage: rupSetZip outPrefix eps smoothCols smoothRows MAG_BIN|SECTION_COUNT"
                            + " groupStep targetZip [targetZip ...]");
            System.exit(1);
        }
        long t0 = System.currentTimeMillis();
        FaultSystemRupSet rupSet = FaultSystemRupSet.load(new File(args[0]));
        List<double[]> targets = new ArrayList<>();
        for (int i = 7; i < args.length; i++) targets.add(readTargets(new File(args[i])));
        ThinningMisfitEquivalence thinning = new ThinningMisfitEquivalence(rupSet, targets);
        thinning.eps = Double.parseDouble(args[2]);
        thinning.smoothCols = Integer.parseInt(args[3]);
        thinning.smoothRows = Integer.parseInt(args[4]);
        thinning.groupType = GroupType.valueOf(args[5]);
        thinning.groupStep = Double.parseDouble(args[6]);
        List<Integer> kept = thinning.thin();
        RuptureSubSetMappings mappings = rupSet.getModule(RuptureSubSetMappings.class);
        List<Integer> out = new ArrayList<>();
        for (int r : kept) out.add(mappings == null ? r : mappings.getOrigRupID(r));
        Collections.sort(out);
        String prefix = args[1];
        try (PrintWriter w = new PrintWriter(prefix + ".txt")) {
            out.forEach(w::println);
        }
        List<int[]> gaps = thinning.coverageGaps(kept, thinning.groups);
        Map<Integer, Integer> gapsPerGroup = new TreeMap<>();
        for (int[] g : gaps) gapsPerGroup.merge(g[1], 1, Integer::sum);
        try (PrintWriter w = new PrintWriter(prefix + "-groups.csv")) {
            w.println("group,ruptures,kept,gaps");
            for (int key : thinning.groups.keySet()) {
                w.printf(
                        "%s,%d,%d,%d%n",
                        thinning.groupLabel(key),
                        thinning.groups.get(key).size(),
                        thinning.keptPerGroup.get(key).size(),
                        gapsPerGroup.getOrDefault(key, 0));
            }
        }
        try (PrintWriter w = new PrintWriter(prefix + "-gaps.csv")) {
            w.println("section,col,row,group");
            for (int[] g : gaps)
                w.printf(
                        "%d,%d,%d,%s%n",
                        g[0],
                        thinning.sectCol[g[0]],
                        thinning.sectRow[g[0]],
                        thinning.groupLabel(g[1]));
        }
        int magGaps = thinning.coverageGaps(kept, thinning.magBinGroups(0.1)).size();
        int inGroups = thinning.groups.values().stream().mapToInt(List::size).sum();
        System.out.printf(
                "eps %s smooth %d x %d, %s %s: %d groups, %d of %d ruptures grouped, %d kept,"
                        + " %d section x group gaps, %d section x M0.1-bin gaps, %.1f s%n",
                args[2],
                thinning.smoothCols,
                thinning.smoothRows,
                thinning.groupType,
                args[6],
                thinning.groups.size(),
                inGroups,
                rupSet.getNumRuptures(),
                kept.size(),
                gaps.size(),
                magGaps,
                (System.currentTimeMillis() - t0) / 1000.0);
    }
}
