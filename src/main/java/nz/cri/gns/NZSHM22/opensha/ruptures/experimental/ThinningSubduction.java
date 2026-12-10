package nz.cri.gns.NZSHM22.opensha.ruptures.experimental;

import com.google.common.base.Preconditions;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.opensha.sha.earthquake.faultSysSolution.FaultSystemRupSet;
import org.opensha.sha.earthquake.faultSysSolution.modules.ClusterRuptures;
import org.opensha.sha.earthquake.faultSysSolution.ruptures.ClusterRupture;
import org.opensha.sha.faultSurface.FaultSection;

public class ThinningSubduction {

    final FaultSystemRupSet rupSet;
    List<RuptureExtent> extents;
    final Map<ClusterRupture, Integer> ruptureIndices;
    final Extent extent;

    public ThinningSubduction(FaultSystemRupSet rupSet, Predicate<String> sectionSelector) {
        this.rupSet = rupSet;
        ClusterRuptures cRups = rupSet.getModule(ClusterRuptures.class);
        if (cRups == null) {
            // assume single stranded for our purposes here
            cRups = ClusterRuptures.singleStranded(rupSet);
        }
        List<ClusterRupture> ruptures = new ArrayList<>(cRups.getAll());
        ruptureIndices = new HashMap<>();
        for (int r = 0; r < ruptures.size(); r++) {
            ruptureIndices.put(ruptures.get(r), r);
        }
        extents =
                ruptures.stream()
                        .filter(r -> sectionSelector.test(r.clusters[0].startSect.getSectionName()))
                        .map(RuptureExtent::new)
                        .collect(Collectors.toList());
        extent =
                new Extent(
                        rupSet.getFaultSectionDataList().stream()
                                .filter(s -> sectionSelector.test(s.getSectionName()))
                                .collect(Collectors.toList()));
    }

    public List<Integer> getIds() {
        return extents.stream().map(RuptureExtent::getIndex).collect(Collectors.toList());
    }

    public List<ClusterRupture> getRuptures() {
        return extents.stream().map(e -> e.rupture).collect(Collectors.toList());
    }

    /**
     * For each rupture size (number of sections), keeps a small subset of ruptures that still
     * covers every section covered by the ruptures of that size before filtering.
     *
     * <p>Uses greedy set cover: repeatedly take the uncovered section with the fewest candidate
     * ruptures and keep the candidate that covers the most uncovered sections (ties: lowest rupture
     * index). Redundant ruptures are then pruned.
     *
     * <p>Run after {@link #filterBySize(double)} so that only kept sizes are processed.
     */
    public void filterByCoverage() {
        Map<Integer, List<RuptureExtent>> bySize = new TreeMap<>();
        for (RuptureExtent extent : extents) {
            bySize.computeIfAbsent(extent.sections.size(), k -> new ArrayList<>()).add(extent);
        }
        List<RuptureExtent> result = new ArrayList<>();
        for (List<RuptureExtent> candidates : bySize.values()) {
            result.addAll(coverGreedy(candidates));
        }
        extents = result;
    }

    protected List<RuptureExtent> coverGreedy(List<RuptureExtent> candidates) {
        candidates.sort(Comparator.comparingInt(RuptureExtent::getIndex));
        Map<Integer, List<RuptureExtent>> candidatesPerSection = new HashMap<>();
        for (RuptureExtent candidate : candidates) {
            for (FaultSection section : candidate.sections) {
                candidatesPerSection
                        .computeIfAbsent(section.getSectionId(), k -> new ArrayList<>())
                        .add(candidate);
            }
        }
        Set<Integer> uncovered = new HashSet<>(candidatesPerSection.keySet());
        List<RuptureExtent> chosen = new ArrayList<>();

        while (!uncovered.isEmpty()) {
            int rarest =
                    uncovered.stream()
                            .min(
                                    Comparator.comparingInt(
                                                    (Integer s) ->
                                                            candidatesPerSection.get(s).size())
                                            .thenComparingInt(s -> s))
                            .get();
            RuptureExtent best = null;
            int bestCount = -1;
            // candidates are sorted by rupture index, so ties go to the lowest index
            for (RuptureExtent candidate : candidatesPerSection.get(rarest)) {
                int count = 0;
                for (FaultSection section : candidate.sections) {
                    if (uncovered.contains(section.getSectionId())) {
                        count++;
                    }
                }
                if (count > bestCount) {
                    best = candidate;
                    bestCount = count;
                }
            }
            chosen.add(best);
            for (FaultSection section : best.sections) {
                uncovered.remove(section.getSectionId());
            }
        }

        // prune ruptures whose sections are all covered by other chosen ruptures
        Map<Integer, Integer> coverCount = new HashMap<>();
        for (RuptureExtent extent : chosen) {
            for (FaultSection section : extent.sections) {
                coverCount.merge(section.getSectionId(), 1, Integer::sum);
            }
        }
        List<RuptureExtent> result = new ArrayList<>();
        for (RuptureExtent extent : chosen) {
            boolean redundant =
                    extent.sections.stream()
                            .allMatch(section -> coverCount.get(section.getSectionId()) > 1);
            if (redundant) {
                for (FaultSection section : extent.sections) {
                    coverCount.merge(section.getSectionId(), -1, Integer::sum);
                }
            } else {
                result.add(extent);
            }
        }
        return result;
    }

    public void filterBySize(double increase) {
        List<RuptureExtent> result = new ArrayList<>();
        List<RuptureExtent> sorted =
                extents.stream().sorted(RuptureExtent.comp).collect(Collectors.toList());
        int nextSize = Integer.MIN_VALUE;
        int currentSize = Integer.MIN_VALUE;
        for (RuptureExtent extent : sorted) {
            if (extent.sections.size() == currentSize) {
                result.add(extent);
            } else if (extent.sections.size() >= nextSize) {
                result.add(extent);
                currentSize = extent.sections.size();
                nextSize = currentSize + (int) Math.max(1, currentSize * increase);
            }
        }
        extents = result;
    }

    public static class Extent {

        public static class MinMax {
            public int min = Integer.MAX_VALUE;
            public int max = Integer.MIN_VALUE;

            public void add(int value) {
                min = Math.min(min, value);
                max = Math.max(max, value);
            }

            public int getLength() {
                return max - min + 1;
            }
        }

        static final Pattern ROW_COL_PATTERN = Pattern.compile("col: (\\d+), row: (\\d+)");
        public final MinMax cols = new MinMax();
        public final MinMax rows = new MinMax();
        public final List<? extends FaultSection> sections;

        public Extent(List<? extends FaultSection> sections) {
            this.sections = sections;
            for (FaultSection section : sections) {
                Matcher matcher = ROW_COL_PATTERN.matcher(section.getSectionName());
                Preconditions.checkState(matcher.find());
                int col = Integer.parseInt(matcher.group(1));
                int row = Integer.parseInt(matcher.group(2));
                cols.add(col);
                rows.add(row);
            }
        }

        public static Comparator<Extent> comp =
                Comparator.comparingInt((Extent e) -> e.sections.size())
                        .thenComparingInt(e -> e.cols.min)
                        .thenComparingInt(e -> e.rows.min);
    }

    public class RuptureExtent extends Extent {
        public final ClusterRupture rupture;

        public RuptureExtent(ClusterRupture rupture) {
            super(rupture.buildOrderedSectionList());
            this.rupture = rupture;
        }

        int getIndex() {
            return ruptureIndices.get(rupture);
        }
    }
}
