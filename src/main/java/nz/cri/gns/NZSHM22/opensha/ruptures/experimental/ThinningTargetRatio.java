package nz.cri.gns.NZSHM22.opensha.ruptures.experimental;

import com.google.common.base.Preconditions;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.*;
import nz.cri.gns.NZSHM22.opensha.inversion.MFDManipulation;
import org.opensha.sha.earthquake.faultSysSolution.FaultSystemRupSet;
import org.opensha.sha.earthquake.faultSysSolution.modules.RuptureSubSetMappings;

/**
 * Thins a rupture set so that every section keeps ruptures in which it is (nearly) the
 * lowest-target section ("approach 7").
 *
 * <p>For each target set (deformation model), section h and magnitude bin, keep at least one
 * rupture r with h in r and min over s in r of t_s >= alpha_h * t_h, wherever the full rupture set
 * has one. Targets are floored at {@link #floor}. The kept set is the union over target sets.
 *
 * <p>Magnitude bins are the NZSHM MFD bins, {@link MFDManipulation#MAG_BINS}, assigned with
 * getClosestXIndex as in the MFD inversion constraint.
 *
 * <p>Relaxation: alpha*_h = max over r containing h of min_{s in r} t_s / t_h is the largest alpha
 * at which h has a candidate. alpha_h = alpha if alpha*_h >= alpha, otherwise alpha - k * delta for
 * the smallest k with alpha - k * delta <= alpha*_h. If that is <= 0, alpha_h = alpha*_h. With
 * delta <= 0 there is no relaxation: sections without a candidate at alpha are skipped.
 *
 * <p>Per-bin relaxation ({@link #relaxPerBin}): the same, but per (h, bin): alpha*_{h,b} = max over
 * r containing h in bin b, and alpha_{h,b} from alpha*_{h,b}. Every (h, b) pair of the full rupture
 * set then has a candidate, so no section x bin pair is lost (needs delta > 0).
 *
 * <p>Cover: rupture r covers (h, bin(r)) for every h in r with min_{s in r} t_s >= alpha_{h,bin(r)}
 * * t_h, where alpha_{h,b} = alpha_h unless relaxing per bin. Lazy greedy set cover per target set
 * of all coverable (h, bin) pairs. Ties: prefer ruptures kept for an earlier target set, then the
 * lowest index.
 */
public class ThinningTargetRatio {

    static final double TOL = 1e-12;

    final FaultSystemRupSet rupSet;
    final List<double[]> targets;
    final int nSect, nRup;
    final int[] rupBin;
    final int[][] rupSects;

    /** target floor, m/yr */
    public double floor = 1e-4;

    public double alpha = 0.8;

    /** relaxation step; <= 0 means no relaxation */
    public double relaxStep = 0.05;

    /** relax per (section, bin) instead of per section */
    public boolean relaxPerBin = false;

    // results of thin(), per target set
    public double[][] alphaStar, alphaUsed;
    public int[][] candidates; // [target][section] candidate ruptures over all bins
    public int[] keptPerTarget, pairsPerTarget, skippedPerTarget, relaxedPerTarget;
    // per-bin relaxation only: (h, bin) pairs relaxed below alpha, per target set
    public int[] relaxedPairsPerTarget;
    // per-bin relaxation only: alpha_{h,b} per target set, pair key -> alpha used
    public List<Map<Long, Double>> alphaUsedPerPair;

    public ThinningTargetRatio(FaultSystemRupSet rupSet, List<double[]> targets) {
        this.rupSet = rupSet;
        this.targets = targets;
        nSect = rupSet.getNumSections();
        nRup = rupSet.getNumRuptures();
        for (double[] t : targets) {
            Preconditions.checkArgument(t.length == nSect, "target length != section count");
        }
        rupBin = new int[nRup];
        rupSects = new int[nRup][];
        for (int r = 0; r < nRup; r++) {
            rupBin[r] = magBin(rupSet.getMagForRup(r));
            rupSects[r] = rupSet.getSectionsIndicesForRup(r).stream().mapToInt(i -> i).toArray();
        }
    }

    /** NZSHM MFD bin index of a magnitude. */
    public static int magBin(double mag) {
        return MFDManipulation.MAG_BINS.getClosestXIndex(mag);
    }

    /** Lower edge of a NZSHM MFD bin. */
    public static double binLowerEdge(int bin) {
        return MFDManipulation.MAG_BINS.getX(bin) - MFDManipulation.MAG_BINS.getDelta() / 2;
    }

    double relaxedAlpha(double star) {
        if (star >= alpha - TOL) return alpha;
        if (relaxStep <= 0) return alpha; // no relaxation: no candidates, skipped
        int k = (int) Math.ceil((alpha - star) / relaxStep - 1e-9);
        double a = alpha - k * relaxStep;
        return a > TOL ? a : star;
    }

    /** Runs the cover for every target set; returns kept rupture indices, sorted. */
    public List<Integer> thin() {
        int nT = targets.size();
        alphaStar = new double[nT][nSect];
        alphaUsed = new double[nT][nSect];
        candidates = new int[nT][nSect];
        keptPerTarget = new int[nT];
        pairsPerTarget = new int[nT];
        skippedPerTarget = new int[nT];
        relaxedPerTarget = new int[nT];
        relaxedPairsPerTarget = new int[nT];
        alphaUsedPerPair = new ArrayList<>();
        BitSet kept = new BitSet(nRup);
        for (int ti = 0; ti < nT; ti++) {
            double[] t = targets.get(ti).clone();
            for (int s = 0; s < nSect; s++) t[s] = Math.max(t[s], floor);
            double[] minT = new double[nRup];
            double[] star = alphaStar[ti];
            Map<Long, Double> pairStar = new HashMap<>();
            for (int r = 0; r < nRup; r++) {
                double m = Double.MAX_VALUE;
                for (int s : rupSects[r]) m = Math.min(m, t[s]);
                minT[r] = m;
                for (int s : rupSects[r]) {
                    star[s] = Math.max(star[s], m / t[s]);
                    pairStar.merge(pairKey(s, rupBin[r]), m / t[s], Math::max);
                }
            }
            Map<Long, Double> pairAlpha = new HashMap<>();
            if (relaxPerBin) {
                for (Map.Entry<Long, Double> e : pairStar.entrySet()) {
                    double pa = relaxedAlpha(e.getValue());
                    pairAlpha.put(e.getKey(), pa);
                    if (pa < alpha - TOL) relaxedPairsPerTarget[ti]++;
                }
            }
            alphaUsedPerPair.add(pairAlpha);
            double[] a = alphaUsed[ti];
            for (int s = 0; s < nSect; s++) {
                if (star[s] == 0) {
                    a[s] = Double.NaN;
                    System.err.println("section " + s + " is in no rupture, skipped");
                    continue;
                }
                a[s] = relaxedAlpha(star[s]);
                if (star[s] < a[s] - TOL) skippedPerTarget[ti]++;
                else if (a[s] < alpha - TOL) relaxedPerTarget[ti]++;
            }
            // cover sets: pair key = h * nBins + bin
            long[][] cover = new long[nRup][];
            Set<Long> pairs = new HashSet<>();
            for (int r = 0; r < nRup; r++) {
                List<Long> c = new ArrayList<>();
                for (int s : rupSects[r]) {
                    double as = relaxPerBin ? pairAlpha.get(pairKey(s, rupBin[r])) : a[s];
                    if (!Double.isNaN(as) && minT[r] >= as * t[s] * (1 - TOL)) {
                        c.add(pairKey(s, rupBin[r]));
                        candidates[ti][s]++;
                    }
                }
                cover[r] = c.stream().mapToLong(Long::longValue).toArray();
                pairs.addAll(c);
            }
            pairsPerTarget[ti] = pairs.size();
            BitSet chosen = greedy(cover, pairs, kept);
            keptPerTarget[ti] = chosen.cardinality();
            kept.or(chosen);
        }
        List<Integer> result = new ArrayList<>();
        kept.stream().forEach(result::add);
        return result;
    }

    static long pairKey(int section, int bin) {
        return ((long) section << 32) | bin;
    }

    /** Lazy greedy set cover; ties: ruptures in prefer first, then lowest index. */
    static BitSet greedy(long[][] cover, Set<Long> pairs, BitSet prefer) {
        Set<Long> uncovered = new HashSet<>(pairs);
        // entries {-gain, preferred ? 0 : 1, index}
        PriorityQueue<int[]> heap =
                new PriorityQueue<>(
                        Comparator.<int[]>comparingInt(e -> e[0])
                                .thenComparingInt(e -> e[1])
                                .thenComparingInt(e -> e[2]));
        for (int r = 0; r < cover.length; r++) {
            if (cover[r].length > 0)
                heap.add(new int[] {-cover[r].length, prefer.get(r) ? 0 : 1, r});
        }
        BitSet chosen = new BitSet(cover.length);
        while (!uncovered.isEmpty()) {
            int[] e = heap.poll();
            int r = e[2];
            int gain = 0;
            for (long p : cover[r]) if (uncovered.contains(p)) gain++;
            if (gain == 0) continue;
            if (gain < -e[0]) {
                e[0] = -gain;
                heap.add(e);
                continue;
            }
            chosen.set(r);
            for (long p : cover[r]) uncovered.remove(p);
        }
        return chosen;
    }

    /** Section x bin pairs some rupture touches but no kept rupture does: {section, bin}. */
    public List<int[]> coverageGaps(Collection<Integer> kept) {
        Set<Long> full = new HashSet<>(), thinned = new HashSet<>();
        Set<Integer> keptSet = new HashSet<>(kept);
        for (int r = 0; r < nRup; r++) {
            for (int s : rupSects[r]) {
                full.add(pairKey(s, rupBin[r]));
                if (keptSet.contains(r)) thinned.add(pairKey(s, rupBin[r]));
            }
        }
        List<int[]> gaps = new ArrayList<>();
        for (long k : full)
            if (!thinned.contains(k)) gaps.add(new int[] {(int) (k >> 32), (int) k});
        gaps.sort(Comparator.<int[]>comparingInt(g -> g[1]).thenComparingInt(g -> g[0]));
        return gaps;
    }

    /**
     * Usage: ThinningTargetRatio rupSetZip outPrefix alpha relaxStep floorMmPerYr
     * SECTION|SECTION_BIN targetZip...
     *
     * <p>rupSetZip: rupture set (or solution) with the inversion magnitudes. targetZip: one per
     * deformation model, targets from ruptures/sect_slip_rates.csv (m/yr). relaxStep <= 0: no
     * relaxation. SECTION: relax per section, SECTION_BIN: relax per (section, bin). Writes
     * outPrefix.txt (kept ids; original ids if the rupset has RuptureSubSetMappings),
     * outPrefix-bins.csv (per bin: ruptures, kept, section gaps), outPrefix-gaps.csv (section x bin
     * pairs lost) and outPrefix-sections.csv (per target set and section: target, alpha*, alpha
     * used, candidates, kept ruptures containing the section).
     */
    public static void main(String[] args) throws IOException {
        if (args.length < 7) {
            System.err.println(
                    "usage: rupSetZip outPrefix alpha relaxStep floorMmPerYr SECTION|SECTION_BIN"
                            + " targetZip [targetZip ...]");
            System.exit(1);
        }
        long t0 = System.currentTimeMillis();
        FaultSystemRupSet rupSet = FaultSystemRupSet.load(new File(args[0]));
        List<double[]> targets = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int i = 6; i < args.length; i++) {
            targets.add(ThinningMisfitEquivalence.readTargets(new File(args[i])));
            names.add(new File(args[i]).getName().replaceAll("\\.zip$", ""));
        }
        ThinningTargetRatio thinning = new ThinningTargetRatio(rupSet, targets);
        thinning.alpha = Double.parseDouble(args[2]);
        thinning.relaxStep = Double.parseDouble(args[3]);
        thinning.floor = Double.parseDouble(args[4]) * 1e-3;
        Preconditions.checkArgument(
                args[5].equals("SECTION") || args[5].equals("SECTION_BIN"),
                "relax mode must be SECTION or SECTION_BIN");
        thinning.relaxPerBin = args[5].equals("SECTION_BIN");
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
        Map<Integer, Integer> gapsPerBin = new TreeMap<>();
        for (int[] g : gaps) gapsPerBin.merge(g[1], 1, Integer::sum);
        Map<Integer, int[]> bins = new TreeMap<>();
        Set<Integer> keptSet = new HashSet<>(kept);
        for (int r = 0; r < thinning.nRup; r++) {
            int[] c = bins.computeIfAbsent(thinning.rupBin[r], k -> new int[2]);
            c[0]++;
            if (keptSet.contains(r)) c[1]++;
        }
        try (PrintWriter w = new PrintWriter(prefix + "-bins.csv")) {
            w.println("bin,ruptures,kept,gaps");
            for (Map.Entry<Integer, int[]> e : bins.entrySet()) {
                w.printf(
                        "%.1f,%d,%d,%d%n",
                        binLowerEdge(e.getKey()),
                        e.getValue()[0],
                        e.getValue()[1],
                        gapsPerBin.getOrDefault(e.getKey(), 0));
            }
        }
        try (PrintWriter w = new PrintWriter(prefix + "-gaps.csv")) {
            w.println("section,bin");
            for (int[] g : gaps) w.printf("%d,%.1f%n", g[0], binLowerEdge(g[1]));
        }
        int[] keptPerSect = new int[thinning.nSect];
        for (int r : kept) for (int s : thinning.rupSects[r]) keptPerSect[s]++;
        try (PrintWriter w = new PrintWriter(prefix + "-sections.csv")) {
            w.println("target,section,target_mm,alpha_star,alpha_used,candidates,kept");
            for (int ti = 0; ti < targets.size(); ti++) {
                for (int s = 0; s < thinning.nSect; s++) {
                    w.printf(
                            "%s,%d,%.4f,%.4f,%.4f,%d,%d%n",
                            names.get(ti),
                            s,
                            targets.get(ti)[s] * 1e3,
                            thinning.alphaStar[ti][s],
                            thinning.alphaUsed[ti][s],
                            thinning.candidates[ti][s],
                            keptPerSect[s]);
                }
            }
        }
        for (int ti = 0; ti < targets.size(); ti++) {
            System.out.printf(
                    "%s: %d pairs, %d kept, %d sections relaxed, %d skipped, %d pairs relaxed%n",
                    names.get(ti),
                    thinning.pairsPerTarget[ti],
                    thinning.keptPerTarget[ti],
                    thinning.relaxedPerTarget[ti],
                    thinning.skippedPerTarget[ti],
                    thinning.relaxedPairsPerTarget[ti]);
        }
        System.out.printf(
                "alpha %s relaxStep %s floor %s mm/yr %s: %d of %d ruptures kept, %d section x bin"
                        + " gaps, %.1f s%n",
                args[2],
                args[3],
                args[4],
                args[5],
                kept.size(),
                rupSet.getNumRuptures(),
                gaps.size(),
                (System.currentTimeMillis() - t0) / 1000.0);
    }
}
