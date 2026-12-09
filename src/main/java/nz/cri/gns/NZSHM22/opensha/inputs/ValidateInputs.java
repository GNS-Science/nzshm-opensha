package nz.cri.gns.NZSHM22.opensha.inputs;

import java.util.LinkedHashMap;
import java.util.Map;
import nz.cri.gns.NZSHM22.opensha.enumTreeBranches.NZSHM22_DeformationModel;
import nz.cri.gns.NZSHM22.opensha.enumTreeBranches.NZSHM22_FaultModels;

/**
 * Validates input model files: meta data, value ranges, and that the data can be parsed. Errors are
 * printed to stderr. Exits with status 1 if any input is invalid.
 *
 * <pre>
 * ValidateInputs fault &lt;path&gt;
 * ValidateInputs deformation &lt;path&gt; [--fault-model &lt;path&gt;]
 * ValidateInputs all
 * </pre>
 *
 * Paths are below the type's folder in the nzshm-input-models repo, or local files prefixed with
 * {@value InputModel#FILE_PREFIX}. "all" validates the files of all non-deprecated logic tree
 * nodes.
 */
public class ValidateInputs {

    /** Validates one input file of a type. */
    @FunctionalInterface
    interface InputType {
        /**
         * @param path the input file
         * @param faultModel the fault model to check against, or null
         * @return true if the input is valid
         */
        boolean validate(String path, String faultModel);
    }

    /** Input types by command line name. Add new input types here. */
    static final Map<String, InputType> TYPES = new LinkedHashMap<>();

    static {
        TYPES.put("fault", (path, faultModel) -> FaultModel.validate(path));
        TYPES.put("deformation", DeformationModel::validate);
    }

    /** Prints an error of an input to stderr. */
    static void printError(String name, String message) {
        System.err.println(name + ": " + message);
    }

    /** Prints an error of an input to stderr, including the exception and its causes. */
    static void printError(String name, String message, Throwable t) {
        StringBuilder text = new StringBuilder(message);
        Throwable previous = null;
        for (Throwable cause = t; cause != null; cause = cause.getCause()) {
            // wrapping exceptions often use the cause as their message
            if (previous == null || !cause.toString().equals(previous.getMessage())) {
                text.append(text.length() == 0 ? "" : ": ").append(cause);
            }
            previous = cause;
        }
        printError(name, text.toString());
    }

    /** Prints an exception of an input to stderr, including its causes. */
    static void printError(String name, Throwable t) {
        printError(name, "", t);
    }

    /** Validates the files of all non-deprecated logic tree nodes. */
    static boolean validateAll() {
        boolean ok = true;
        for (NZSHM22_FaultModels node : NZSHM22_FaultModels.values()) {
            if (!isDeprecated(node) && node.getFileName() != null) {
                System.out.println("Validating fault model " + node.name());
                ok &= FaultModel.validate(node.getFileName());
            }
        }
        for (NZSHM22_DeformationModel node : NZSHM22_DeformationModel.values()) {
            if (!isDeprecated(node) && node.getFileName() != null) {
                System.out.println("Validating deformation model " + node.name());
                ok &= DeformationModel.validate(node.getFileName(), null);
            }
        }
        return ok;
    }

    /** Returns true if the enum constant is annotated with {@link Deprecated}. */
    public static boolean isDeprecated(Enum<?> node) {
        try {
            return node.getDeclaringClass()
                    .getField(node.name())
                    .isAnnotationPresent(Deprecated.class);
        } catch (NoSuchFieldException x) {
            throw new IllegalStateException(x);
        }
    }

    static void usage() {
        System.err.println("Usage:");
        System.err.println("  ValidateInputs <type> <path> [--fault-model <path>]");
        System.err.println("  ValidateInputs all");
        System.err.println("Types: " + String.join(", ", TYPES.keySet()));
        System.err.println(
                "Paths are below the type's folder in nzshm-input-models, or local files prefixed"
                        + " with "
                        + InputModel.FILE_PREFIX);
        System.exit(2);
    }

    public static void main(String[] args) {
        boolean ok;
        if (args.length == 1 && args[0].equals("all")) {
            ok = validateAll();
        } else {
            if (args.length != 2 && args.length != 4) {
                usage();
            }
            InputType type = TYPES.get(args[0]);
            if (type == null) {
                usage();
            }
            String faultModel = null;
            if (args.length == 4) {
                if (!args[2].equals("--fault-model")) {
                    usage();
                }
                faultModel = args[3];
            }
            ok = type.validate(args[1], faultModel);
        }
        System.out.println(ok ? "Valid." : "Invalid.");
        System.exit(ok ? 0 : 1);
    }
}
