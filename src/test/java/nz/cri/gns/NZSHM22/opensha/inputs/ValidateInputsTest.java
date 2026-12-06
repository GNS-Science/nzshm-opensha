package nz.cri.gns.NZSHM22.opensha.inputs;

import static nz.cri.gns.NZSHM22.opensha.inputs.InputModelMetaDataTest.writeCached;
import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import nz.cri.gns.NZSHM22.opensha.enumTreeBranches.NZSHM22_FaultModels;
import org.junit.Test;

public class ValidateInputsTest {

    static final String CRUSTAL_FM = NZSHM22_FaultModels.CFM_1_0A_DOM_ALL.getFileName();
    static final String CRUSTAL_META =
            "{\"modelName\": \"test\", \"crustal\": true, \"tvzDomain\": \"4\","
                    + " \"partition\": \"CRUSTAL\"}";

    static void writeFaultModel(String name, String meta) throws IOException {
        try (InputStream in = FaultModel.getStream(CRUSTAL_FM)) {
            writeCached(
                    FaultModel.MODELS_PATH + name,
                    new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        writeCached(FaultModel.MODELS_PATH + name + InputModel.META_DATA_SUFFIX, meta);
    }

    static void writeDeformationModel(String name, String data, String meta) throws IOException {
        writeCached(DeformationModel.MODELS_PATH + name, data);
        if (meta != null) {
            writeCached(DeformationModel.MODELS_PATH + name + InputModel.META_DATA_SUFFIX, meta);
        }
    }

    @Test
    public void testStrictMetaDataTypes() {
        InputModelMetaData meta =
                InputModelMetaData.parse("{\"s\": \"yes\", \"f\": 1.5, \"i\": 3}");
        assertEquals(3, meta.getInt("i"));
        assertThrows(() -> meta.getBoolean("s"));
        assertThrows(() -> meta.getBoolean("s", false));
        assertThrows(() -> meta.getInt("f"));
        assertThrows(() -> meta.getInt("s"));
        assertThrows(() -> meta.getString("i"));
    }

    static void assertThrows(Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException x) {
            return;
        }
        fail("Expected an exception");
    }

    @Test
    public void testCheckMetaData() {
        FaultModel.checkMetaData(InputModelMetaData.parse(CRUSTAL_META), "test");
        FaultModel.checkMetaData(
                InputModelMetaData.parse(
                        "{\"modelName\": \"test\", \"crustal\": false, \"parentSectionId\": 10,"
                                + " \"partition\": \"HIKURANGI\"}"),
                "test");
        // subduction without parentSectionId
        assertThrows(
                () ->
                        FaultModel.checkMetaData(
                                InputModelMetaData.parse(
                                        "{\"modelName\": \"test\", \"crustal\": false,"
                                                + " \"partition\": \"HIKURANGI\"}"),
                                "test"));
        // unknown partition
        assertThrows(
                () ->
                        FaultModel.checkMetaData(
                                InputModelMetaData.parse(
                                        CRUSTAL_META.replace("CRUSTAL\"", "NOPE\"")),
                                "test"));
        // custom models are checked too
        assertThrows(
                () ->
                        new FaultModel(
                                InputModelMetaData.parse(
                                        "{\"modelName\": \"test\", \"crustal\": true}")));
    }

    @Test
    public void testParseNamedFaults() throws IOException {
        Map<String, List<Integer>> named =
                FaultModel.parseNamedFaults(stream("Fault A\t1\t2\n\nFault B\t3\n"));
        assertEquals(List.of(1, 2), named.get("Fault A"));
        assertEquals(List.of(3), named.get("Fault B"));
        assertThrowsIO(() -> FaultModel.parseNamedFaults(stream("A\tx\n")));
        assertThrowsIO(() -> FaultModel.parseNamedFaults(stream("A\n")));
    }

    interface IOAction {
        void run() throws IOException;
    }

    static void assertThrowsIO(IOAction action) throws IOException {
        try {
            action.run();
        } catch (RuntimeException x) {
            return;
        }
        fail("Expected an exception");
    }

    static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void testValidFaultModel() {
        assertTrue(FaultModel.validate(CRUSTAL_FM));
    }

    @Test
    public void testFaultModelWithoutMetaData() {
        assertFalse(FaultModel.validate("doesNotExist.xml"));
    }

    @Test
    public void testFaultModelPartitionMismatch() throws IOException {
        writeFaultModel(
                "validatePartition.xml",
                "{\"modelName\": \"test\", \"crustal\": true, \"tvzDomain\": \"4\","
                        + " \"partition\": \"HIKURANGI\"}");
        assertFalse(FaultModel.validate("validatePartition.xml"));
    }

    @Test
    public void testFaultModelMissingTvzDomain() throws IOException {
        writeFaultModel(
                "validateTvz.xml",
                "{\"modelName\": \"test\", \"crustal\": true, \"partition\": \"CRUSTAL\"}");
        assertFalse(FaultModel.validate("validateTvz.xml"));
    }

    // Gson calls toString() on all enum constants, which must not load their meta data
    @Test
    public void testFaultModelsToStringDoesNotLoadMetaData() {
        assertEquals("CFM_1_0A_DOM_ALL", NZSHM22_FaultModels.CFM_1_0A_DOM_ALL.toString());
    }

    @Test
    public void testFaultModelUnknownTvzDomain() throws IOException {
        writeFaultModel(
                "validateTvzUnknown.xml",
                "{\"modelName\": \"test\", \"crustal\": true, \"tvzDomain\": \"no such domain\","
                        + " \"partition\": \"CRUSTAL\"}");
        assertFalse(FaultModel.validate("validateTvzUnknown.xml"));
    }

    @Test
    public void testFaultModelUnparsable() throws IOException {
        writeCached(FaultModel.MODELS_PATH + "validateBroken.xml", "<not xml");
        writeCached(
                FaultModel.MODELS_PATH + "validateBroken.xml" + InputModel.META_DATA_SUFFIX,
                CRUSTAL_META);
        assertFalse(FaultModel.validate("validateBroken.xml"));
    }

    @Test
    public void testNamedFaults() throws IOException {
        writeFaultModel("validateNamed.xml", CRUSTAL_META);
        writeCached(
                FaultModel.MODELS_PATH + "validateNamed.xml.FaultsByNameAlt.txt",
                "Fault A\t0\t1\n");
        assertTrue(FaultModel.validate("validateNamed.xml"));
    }

    @Test
    public void testNamedFaultsUnknownId() throws IOException {
        writeFaultModel("validateNamedId.xml", CRUSTAL_META);
        writeCached(
                FaultModel.MODELS_PATH + "validateNamedId.xml.FaultsByNameAlt.txt",
                "Fault A\t0\t99999\n");
        assertFalse(FaultModel.validate("validateNamedId.xml"));
    }

    @Test
    public void testNamedFaultsUnparsable() throws IOException {
        writeFaultModel("validateNamedBroken.xml", CRUSTAL_META);
        writeCached(
                FaultModel.MODELS_PATH + "validateNamedBroken.xml.FaultsByNameAlt.txt",
                "Fault A\tx\n");
        assertFalse(FaultModel.validate("validateNamedBroken.xml"));
    }

    @Test
    public void testCrustalSectionOutOfRange() throws IOException {
        String xml;
        try (InputStream in = FaultModel.getStream(CRUSTAL_FM)) {
            xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        writeCached(
                FaultModel.MODELS_PATH + "validateRake.xml",
                xml.replaceFirst("aveRake=\"[^\"]*\"", "aveRake=\"500\""));
        writeCached(
                FaultModel.MODELS_PATH + "validateRake.xml" + InputModel.META_DATA_SUFFIX,
                CRUSTAL_META);
        assertFalse(FaultModel.validate("validateRake.xml"));
    }

    @Test
    public void testSubductionTileOutOfRange() throws IOException {
        String fileName = NZSHM22_FaultModels.SBD_HKR_TL_30_TRIM.getFileName();
        assertTrue(FaultModel.validate(fileName));

        String[] lines;
        try (InputStream in = FaultModel.getStream(fileName)) {
            lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R");
        }
        // column 9 is the slip rate
        String[] row = lines[1].split(",");
        row[9] = "-5";
        lines[1] = String.join(",", row);
        writeCached(FaultModel.MODELS_PATH + "validateTile.csv", String.join("\n", lines));
        writeCached(
                FaultModel.MODELS_PATH + "validateTile.csv" + InputModel.META_DATA_SUFFIX,
                "{\"modelName\": \"test\", \"crustal\": false, \"parentSectionId\": 10000,"
                        + " \"partition\": \"HIKURANGI\"}");
        assertFalse(FaultModel.validate("validateTile.csv"));
    }

    @Test
    public void testDuplicateDeformationSectionId() {
        DeformationModel model = DeformationModel.fromData("0, 0, 1, 2\n0, 0, 3, 4\n");
        RuntimeException x = null;
        try {
            model.load();
        } catch (RuntimeException e) {
            x = e;
        }
        assertNotNull(x);
        assertEquals("Error parsing deformation model at line 2", x.getMessage());
        assertEquals("Duplicate section id 0, also at line 1", x.getCause().getMessage());
    }

    @Test
    public void testNegativeDeformation() {
        assertThrows(() -> DeformationModel.fromData("0, 0, -1, 2\n").load());
        assertThrows(() -> DeformationModel.fromData("0, 0, 1, -2\n").load());
    }

    @Test
    public void testValidDeformationModel() throws IOException {
        writeDeformationModel("validateDm.csv", "0, 0, 1, 2\n", "{\"description\": \"d\"}");
        assertTrue(DeformationModel.validate("validateDm.csv", null));
    }

    @Test
    public void testDeformationModelWithoutMetaData() throws IOException {
        writeDeformationModel("validateDmNoMeta.csv", "0, 0, 1, 2\n", null);
        assertFalse(DeformationModel.validate("validateDmNoMeta.csv", null));
    }

    @Test
    public void testDeformationModelBadMetaData() throws IOException {
        writeDeformationModel("validateDmBadMeta.csv", "0, 0, 1, 2\n", "{\"description\": 3}");
        assertFalse(DeformationModel.validate("validateDmBadMeta.csv", null));
    }

    @Test
    public void testDeformationModelNegativeSlip() throws IOException {
        writeDeformationModel("validateDmSlip.csv", "0, 0, -1, 2\n", "{}");
        assertFalse(DeformationModel.validate("validateDmSlip.csv", null));
    }

    @Test
    public void testDeformationModelUnparsable() throws IOException {
        writeDeformationModel("validateDmBroken.csv", "0, 0, x, 2\n", "{}");
        assertFalse(DeformationModel.validate("validateDmBroken.csv", null));
    }

    @Test
    public void testDeformationModelAgainstCrustalFaultModel() throws IOException {
        writeDeformationModel("validateDmFm.csv", "0, 0, 1, 2\n1, 1, 1, 2\n", "{}");
        assertTrue(DeformationModel.validate("validateDmFm.csv", CRUSTAL_FM));

        writeDeformationModel("validateDmFmBad.csv", "0, 99999, 1, 2\n", "{}");
        assertFalse(DeformationModel.validate("validateDmFmBad.csv", CRUSTAL_FM));
    }

    enum TestEnum {
        @Deprecated
        OLD,
        CURRENT
    }

    @Test
    public void testIsDeprecated() {
        assertTrue(ValidateInputs.isDeprecated(TestEnum.OLD));
        assertFalse(ValidateInputs.isDeprecated(TestEnum.CURRENT));
    }
}
