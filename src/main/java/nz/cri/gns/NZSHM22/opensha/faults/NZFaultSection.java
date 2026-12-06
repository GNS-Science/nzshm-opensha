package nz.cri.gns.NZSHM22.opensha.faults;

import com.google.common.base.Preconditions;
import org.dom4j.Element;
import org.opensha.refFaultParamDb.vo.FaultSectionPrefData;

public class NZFaultSection extends FaultSectionPrefData {

    protected String domainNo;
    protected String domainName;

    public String getDomainNo() {
        return domainNo;
    }

    public void setDomainNo(String domainNo) {
        this.domainNo = domainNo;
    }

    public String getDomainName() {
        return domainName;
    }

    public void setDomainName(String domainName) {
        this.domainName = domainName;
    }

    public static NZFaultSection fromXMLMetadata(Element el) {
        FaultSectionPrefData data = FaultSectionPrefData.fromXMLMetadata(el);
        NZFaultSection section = new NZFaultSection();
        section.setFaultSectionPrefData(data);
        section.domainNo = el.attributeValue("domainNo");
        section.domainName = el.attributeValue("domainName");
        checkRanges(section);
        return section;
    }

    /**
     * Checks the values of a section loaded from a fault model file.
     *
     * @throws IllegalArgumentException if a value is out of range
     */
    static void checkRanges(FaultSectionPrefData s) {
        String label = "Section " + s.getSectionId() + " \"" + s.getSectionName() + "\"";
        Preconditions.checkArgument(
                s.getAveRake() >= -180 && s.getAveRake() <= 180,
                "%s has rake %s outside [-180, 180]",
                label,
                s.getAveRake());
        Preconditions.checkArgument(
                s.getOrigAveUpperDepth() >= 0,
                "%s has negative upper depth %s",
                label,
                s.getOrigAveUpperDepth());
        Preconditions.checkArgument(
                s.getOrigAveUpperDepth() < s.getAveLowerDepth(),
                "%s has upper depth %s not above lower depth %s",
                label,
                s.getOrigAveUpperDepth(),
                s.getAveLowerDepth());
        Preconditions.checkArgument(
                s.getOrigAveSlipRate() >= 0,
                "%s has invalid slip rate %s",
                label,
                s.getOrigAveSlipRate());
        // FaultSectionPrefData.fromXMLMetadata() allows a missing std dev
        Preconditions.checkArgument(
                Double.isNaN(s.getOrigSlipRateStdDev()) || s.getOrigSlipRateStdDev() >= 0,
                "%s has negative slip rate std dev %s",
                label,
                s.getOrigSlipRateStdDev());
        Preconditions.checkArgument(
                s.getFaultTrace().size() >= 2, "%s has a trace with fewer than 2 points", label);
    }
}
