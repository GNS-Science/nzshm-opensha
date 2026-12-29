package nz.cri.gns.NZSHM22.opensha.inversion;

import cern.colt.matrix.tdouble.DoubleMatrix2D;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import nz.cri.gns.NZSHM22.opensha.util.ParameterRunner;
import nz.cri.gns.NZSHM22.opensha.util.Parameters;
import org.opensha.sha.earthquake.faultSysSolution.inversion.InversionInputGenerator;
import org.opensha.sha.earthquake.faultSysSolution.inversion.sa.ConstraintRange;

/**
 * Builds the crustal inversion inputs (A, d) for one NZSHM22 branch, as the inversion would, and
 * writes them for an external exact solver. No annealing.
 *
 * <p>Args: params file (toshi meta, key TAB value), rupture set zip, output dir.
 *
 * <p>Writes: A_rows.i32, A_cols.i32, A_vals.f64 (COO, little endian), d.f64, and meta.json
 * (shape, constraint row ranges with weights, inequality rows if any, water level / initial
 * solution non-zero counts, magnitudes). Weights in A are the initial (pre-reweighting) weights.
 */
public class CrustalMatrixExport {

    static void write(Path p, ByteBuffer b) throws IOException {
        b.flip();
        try (FileChannel c =
                FileChannel.open(
                        p,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING)) {
            while (b.hasRemaining()) c.write(b);
        }
    }

    static void writeDoubles(Path p, double[] v) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(8 * v.length).order(ByteOrder.LITTLE_ENDIAN);
        for (double x : v) b.putDouble(x);
        write(p, b);
    }

    static void writeMatrix(Path out, String prefix, DoubleMatrix2D A) throws IOException {
        List<int[]> rc = new ArrayList<>();
        List<Double> vals = new ArrayList<>();
        A.forEachNonZero(
                (r, c, v) -> {
                    rc.add(new int[] {r, c});
                    vals.add(v);
                    return v;
                });
        int n = vals.size();
        ByteBuffer rb = ByteBuffer.allocate(4 * n).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer cb = ByteBuffer.allocate(4 * n).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer vb = ByteBuffer.allocate(8 * n).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) {
            rb.putInt(rc.get(i)[0]);
            cb.putInt(rc.get(i)[1]);
            vb.putDouble(vals.get(i));
        }
        write(out.resolve(prefix + "_rows.i32"), rb);
        write(out.resolve(prefix + "_cols.i32"), cb);
        write(out.resolve(prefix + "_vals.f64"), vb);
        System.out.println(prefix + ": " + A.rows() + " x " + A.columns() + ", nnz " + n);
    }

    static String jsonStr(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    public static void main(String[] args) throws Exception {
        Parameters params = Parameters.fromFile(new File(args[0]));
        Path out = Path.of(args[2]);
        Files.createDirectories(out);

        NZSHM22_CrustalInversionRunner runner = new NZSHM22_CrustalInversionRunner();
        new ParameterRunner(params).setUpCrustalInversionRunner(runner);
        runner.setRuptureSetFile(new File(args[1]));
        runner.configure();
        runner.validateConfig();

        InversionInputGenerator gen = runner.getInversionInputGenerator();
        gen.generateInputs(true);
        gen.columnCompress();

        writeMatrix(out, "A", gen.getA());
        writeDoubles(out.resolve("d.f64"), gen.getD());
        if (gen.getA_ineq() != null) {
            writeMatrix(out, "Aineq", gen.getA_ineq());
            writeDoubles(out.resolve("dineq.f64"), gen.getD_ineq());
        }
        writeDoubles(out.resolve("mags.f64"), gen.getRuptureSet().getMagForAllRups());
        double[] wl = gen.getWaterLevelRates();
        if (wl != null) writeDoubles(out.resolve("waterlevel.f64"), wl);
        double[] init = gen.getInitialSolution();
        int initNz = 0;
        if (init != null) for (double v : init) if (v != 0) initNz++;
        int wlNz = 0;
        if (wl != null) for (double v : wl) if (v != 0) wlNz++;

        StringBuilder sb = new StringBuilder("{\n");
        sb.append(" \"rows\": ").append(gen.getA().rows()).append(",\n");
        sb.append(" \"cols\": ").append(gen.getA().columns()).append(",\n");
        sb.append(" \"rows_ineq\": ")
                .append(gen.getA_ineq() == null ? 0 : gen.getA_ineq().rows())
                .append(",\n");
        sb.append(" \"waterlevel_nonzero\": ").append(wlNz).append(",\n");
        sb.append(" \"initial_nonzero\": ").append(initNz).append(",\n");
        sb.append(" \"ranges\": [\n");
        List<ConstraintRange> ranges = gen.getConstraintRowRanges();
        for (int i = 0; i < ranges.size(); i++) {
            ConstraintRange r = ranges.get(i);
            sb.append("  {\"name\": ")
                    .append(jsonStr(r.name))
                    .append(", \"short\": ")
                    .append(jsonStr(r.shortName))
                    .append(", \"start\": ")
                    .append(r.startRow)
                    .append(", \"end\": ")
                    .append(r.endRow)
                    .append(", \"inequality\": ")
                    .append(r.inequality)
                    .append(", \"weight\": ")
                    .append(r.weight)
                    .append(", \"type\": ")
                    .append(jsonStr(String.valueOf(r.weightingType)))
                    .append("}")
                    .append(i < ranges.size() - 1 ? ",\n" : "\n");
        }
        sb.append(" ]\n}\n");
        Files.writeString(out.resolve("meta.json"), sb.toString());
        System.out.println(sb);
    }
}
