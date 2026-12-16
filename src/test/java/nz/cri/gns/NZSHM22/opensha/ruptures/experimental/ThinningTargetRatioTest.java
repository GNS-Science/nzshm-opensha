package nz.cri.gns.NZSHM22.opensha.ruptures.experimental;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.*;
import org.junit.Test;
import org.opensha.sha.earthquake.faultSysSolution.FaultSystemRupSet;

public class ThinningTargetRatioTest {

    /** Mock rupture set: sections per rupture and magnitudes. */
    static FaultSystemRupSet rupSet(int nSect, double[] mags, int[]... sections) {
        assertEquals(mags.length, sections.length);
        FaultSystemRupSet rupSet = mock(FaultSystemRupSet.class);
        when(rupSet.getNumSections()).thenReturn(nSect);
        when(rupSet.getNumRuptures()).thenReturn(mags.length);
        for (int r = 0; r < mags.length; r++) {
            when(rupSet.getMagForRup(r)).thenReturn(mags[r]);
            List<Integer> s = new ArrayList<>();
            for (int i : sections[r]) s.add(i);
            when(rupSet.getSectionsIndicesForRup(r)).thenReturn(s);
        }
        return rupSet;
    }

    static double[] mags(int n, double mag) {
        double[] m = new double[n];
        Arrays.fill(m, mag);
        return m;
    }

    /** targets in mm/yr -> m/yr */
    static double[] mm(double... t) {
        return Arrays.stream(t).map(x -> x * 1e-3).toArray();
    }

    static ThinningTargetRatio thinning(
            FaultSystemRupSet rupSet, double alpha, double relaxStep, double[]... targets) {
        ThinningTargetRatio t = new ThinningTargetRatio(rupSet, Arrays.asList(targets));
        t.alpha = alpha;
        t.relaxStep = relaxStep;
        return t;
    }

    @Test
    public void testMagBinsAreNzshmMfdBins() {
        // NZSHM MFD bins: centres x.x5, width 0.1, so edges at x.x0
        assertEquals(ThinningTargetRatio.magBin(7.5), ThinningTargetRatio.magBin(7.55));
        assertEquals(ThinningTargetRatio.magBin(7.5), ThinningTargetRatio.magBin(7.5999));
        assertEquals(ThinningTargetRatio.magBin(7.5) + 1, ThinningTargetRatio.magBin(7.6));
        assertEquals(7.5, ThinningTargetRatio.binLowerEdge(ThinningTargetRatio.magBin(7.53)), 1e-9);
        assertEquals(9.6, ThinningTargetRatio.binLowerEdge(ThinningTargetRatio.magBin(9.62)), 1e-9);
    }

    @Test
    public void testKeepsRuptureWithoutLowNeighbour() {
        // section 0: 10 mm/yr, section 1: 1 mm/yr
        // r0 = {0, 1}: only a candidate for section 1; r1 = {0}: candidate for section 0
        FaultSystemRupSet rupSet = rupSet(2, mags(2, 7.55), new int[] {0, 1}, new int[] {0});
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0.05, mm(10, 1));
        assertEquals(List.of(0, 1), t.thin());
        assertEquals(1, t.candidates[0][0]);
        assertEquals(1, t.candidates[0][1]);
        assertEquals(0, t.relaxedPerTarget[0]);
    }

    @Test
    public void testAlphaTolerance() {
        // section 1 is 0.85 of section 0: {0, 1} is a candidate for 0 at alpha 0.8, not at 0.9
        FaultSystemRupSet rupSet = rupSet(2, mags(2, 7.55), new int[] {0, 1}, new int[] {0});
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0, mm(10, 8.5));
        assertEquals(List.of(0), t.thin());
        t = thinning(rupSet, 0.9, 0, mm(10, 8.5));
        assertEquals(List.of(0, 1), t.thin());
    }

    @Test
    public void testGreedyPrefersLargerCover() {
        // equal targets: {0, 1, 2} covers all three sections
        FaultSystemRupSet rupSet =
                rupSet(3, mags(3, 7.55), new int[] {0}, new int[] {1}, new int[] {0, 1, 2});
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0.05, mm(5, 5, 5));
        assertEquals(List.of(2), t.thin());
        assertEquals(3, t.pairsPerTarget[0]);
    }

    @Test
    public void testTiesGoToLowestIndex() {
        FaultSystemRupSet rupSet = rupSet(1, mags(2, 7.55), new int[] {0}, new int[] {0});
        assertEquals(List.of(0), thinning(rupSet, 0.8, 0.05, mm(5)).thin());
    }

    @Test
    public void testEveryBinCovered() {
        // same section, two magnitude bins: one rupture per bin
        FaultSystemRupSet rupSet =
                rupSet(
                        1,
                        new double[] {7.55, 7.58, 7.65},
                        new int[] {0},
                        new int[] {0},
                        new int[] {0});
        assertEquals(List.of(0, 2), thinning(rupSet, 0.8, 0.05, mm(5)).thin());
    }

    @Test
    public void testRelaxation() {
        // section 0: 10, sections 1, 2: 1 mm/yr. Section 0 is only in {0, 1}: alpha* = 0.1
        FaultSystemRupSet rupSet = rupSet(3, mags(2, 7.55), new int[] {0, 1}, new int[] {1, 2});
        double[] target = mm(10, 1, 1);

        // no relaxation: section 0 skipped, {1, 2} covers sections 1 and 2
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0, target);
        assertEquals(List.of(1), t.thin());
        assertEquals(1, t.skippedPerTarget[0]);
        assertEquals(0, t.relaxedPerTarget[0]);

        // relaxation: alpha_0 = 0.8 - 14 * 0.05 = 0.1, {0, 1} kept for section 0
        t = thinning(rupSet, 0.8, 0.05, target);
        assertEquals(List.of(0, 1), t.thin());
        assertEquals(0.1, t.alphaStar[0][0], 1e-9);
        assertEquals(0.1, t.alphaUsed[0][0], 1e-9);
        assertEquals(0.8, t.alphaUsed[0][1], 1e-9);
        assertEquals(0, t.skippedPerTarget[0]);
        assertEquals(1, t.relaxedPerTarget[0]);
    }

    @Test
    public void testRelaxationRoundsDownToGrid() {
        // alpha* = 0.62: alpha_h = 0.6 (grid 0.8, 0.75, ..., 0.6)
        FaultSystemRupSet rupSet = rupSet(2, mags(1, 7.55), new int[] {0, 1});
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0.05, mm(10, 6.2));
        t.thin();
        assertEquals(0.62, t.alphaStar[0][0], 1e-9);
        assertEquals(0.6, t.alphaUsed[0][0], 1e-9);
    }

    @Test
    public void testFloor() {
        // both targets below the 0.1 mm/yr floor: equal after flooring, {0, 1} covers both
        FaultSystemRupSet rupSet =
                rupSet(2, mags(3, 7.55), new int[] {0}, new int[] {1}, new int[] {0, 1});
        ThinningTargetRatio t = thinning(rupSet, 1.0, 0.05, mm(0.0, 0.05));
        assertEquals(List.of(2), t.thin());
    }

    @Test
    public void testUnionOverTargetsPrefersKept() {
        // r0 = {0}, r1 = {0, 1}
        FaultSystemRupSet rupSet = rupSet(2, mags(2, 7.55), new int[] {0}, new int[] {0, 1});
        // DM 0 equal targets: r1 covers both sections.
        // DM 1: section 0 is the min of both (tie, gain 1); section 1 has no candidate, skipped.
        // Alone, DM 1 keeps r0 (lowest index); after DM 0 it keeps the already kept r1.
        assertEquals(List.of(0), thinning(rupSet, 0.8, 0, mm(1, 10)).thin());
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0, mm(5, 5), mm(1, 10));
        assertEquals(List.of(1), t.thin());
        assertEquals(1, t.keptPerTarget[0]);
        assertEquals(1, t.keptPerTarget[1]);
        assertEquals(1, t.skippedPerTarget[1]);
    }

    /**
     * Section 0: 10, section 1: 1 mm/yr. Bin 7.5: r0 = {0}, r1 = {0, 1}. Bin 8.0: r2 = {1}, r3 =
     * {0, 1}. Section 0 has alpha* 1 overall, but only 0.1 in bin 8.0.
     */
    static FaultSystemRupSet binGapRupSet() {
        return rupSet(
                2,
                new double[] {7.55, 7.55, 8.05, 8.05},
                new int[] {0},
                new int[] {0, 1},
                new int[] {1},
                new int[] {0, 1});
    }

    @Test
    public void testSectionRelaxationLeavesBinGap() {
        FaultSystemRupSet rupSet = binGapRupSet();
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0.05, mm(10, 1));
        List<Integer> kept = t.thin();
        // (1, 8.0): r2 and r3 tie, r2 wins (lowest index); (0, 8.0) has no candidate at 0.8
        assertEquals(List.of(0, 1, 2), kept);
        assertEquals(0, t.relaxedPerTarget[0]);
        assertEquals(0, t.relaxedPairsPerTarget[0]);
        List<int[]> gaps = t.coverageGaps(kept);
        assertEquals(1, gaps.size());
        assertArrayEquals(new int[] {0, ThinningTargetRatio.magBin(8.05)}, gaps.get(0));
    }

    @Test
    public void testPerBinRelaxationFillsGap() {
        FaultSystemRupSet rupSet = binGapRupSet();
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0.05, mm(10, 1));
        t.relaxPerBin = true;
        List<Integer> kept = t.thin();
        // alpha_{0, 8.0} = 0.1: r3 covers (0, 8.0) and (1, 8.0)
        assertEquals(List.of(0, 1, 3), kept);
        assertTrue(t.coverageGaps(kept).isEmpty());
        assertEquals(4, t.pairsPerTarget[0]);
        assertEquals(1, t.relaxedPairsPerTarget[0]);
        Map<Long, Double> pa = t.alphaUsedPerPair.get(0);
        int b75 = ThinningTargetRatio.magBin(7.55), b80 = ThinningTargetRatio.magBin(8.05);
        assertEquals(0.8, pa.get(ThinningTargetRatio.pairKey(0, b75)), 1e-9);
        assertEquals(0.1, pa.get(ThinningTargetRatio.pairKey(0, b80)), 1e-9);
        assertEquals(0.8, pa.get(ThinningTargetRatio.pairKey(1, b80)), 1e-9);
    }

    @Test
    public void testPerBinRelaxationRoundsDownToGrid() {
        // alpha*_{0, b} = 0.62 -> 0.6
        FaultSystemRupSet rupSet = rupSet(2, mags(1, 7.55), new int[] {0, 1});
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0.05, mm(10, 6.2));
        t.relaxPerBin = true;
        t.thin();
        long key = ThinningTargetRatio.pairKey(0, ThinningTargetRatio.magBin(7.55));
        assertEquals(0.6, t.alphaUsedPerPair.get(0).get(key), 1e-9);
    }

    @Test
    public void testPerBinSameAsSectionWithoutRelaxation() {
        // nothing needs relaxing: both modes keep the same ruptures
        FaultSystemRupSet rupSet =
                rupSet(
                        3,
                        new double[] {7.55, 7.55, 8.05, 8.05},
                        new int[] {0, 1},
                        new int[] {2},
                        new int[] {0, 1, 2},
                        new int[] {1});
        double[] target = mm(5, 5, 5);
        ThinningTargetRatio section = thinning(rupSet, 0.8, 0.05, target);
        ThinningTargetRatio perBin = thinning(rupSet, 0.8, 0.05, target);
        perBin.relaxPerBin = true;
        assertEquals(section.thin(), perBin.thin());
        assertEquals(0, perBin.relaxedPairsPerTarget[0]);
    }

    @Test
    public void testPerBinRelaxationPerTargetSet() {
        // DM 0 needs no relaxation; DM 1 relaxes (0, 8.0)
        FaultSystemRupSet rupSet = binGapRupSet();
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0.05, mm(5, 5), mm(10, 1));
        t.relaxPerBin = true;
        List<Integer> kept = t.thin();
        assertEquals(0, t.relaxedPairsPerTarget[0]);
        assertEquals(1, t.relaxedPairsPerTarget[1]);
        assertTrue(kept.contains(3));
        assertTrue(t.coverageGaps(kept).isEmpty());
    }

    @Test
    public void testCoverageGaps() {
        FaultSystemRupSet rupSet =
                rupSet(2, new double[] {7.55, 8.05}, new int[] {0}, new int[] {0, 1});
        ThinningTargetRatio t = thinning(rupSet, 0.8, 0.05, mm(5, 5));
        List<int[]> gaps = t.coverageGaps(List.of(0));
        assertEquals(2, gaps.size());
        int bin = ThinningTargetRatio.magBin(8.05);
        assertArrayEquals(new int[] {0, bin}, gaps.get(0));
        assertArrayEquals(new int[] {1, bin}, gaps.get(1));
        assertTrue(t.coverageGaps(List.of(0, 1)).isEmpty());
    }
}
