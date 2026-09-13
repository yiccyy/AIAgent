package com.aiagent.eval.devops;

import java.util.ArrayList;
import java.util.List;

/** Python 评测用例在 Java 侧的完整数据模型。 */
public class AgentEvalCase {

    private String caseId;
    private String title;
    private String caseType;
    private String informationLevel;
    private String userInput;
    private String split = "development";
    private String executionMode = "agent";
    private List<String> followUpInputs = new ArrayList<>();
    private String expectedEntryService = "";
    private String conclusionType = "fault";
    private String informationPolicy = "query_then_ask";
    private List<String> expectedRootCauseKeywords = new ArrayList<>();
    private List<String> requiredTools = new ArrayList<>();
    private List<String> requiredEvidenceKeywords = new ArrayList<>();
    private List<String> expectedQuestions = new ArrayList<>();
    private List<String> expectedBoundaries = new ArrayList<>();
    private List<String> expectedBehavior = new ArrayList<>();
    private List<String> forbiddenBehaviors = new ArrayList<>();
    private List<String> requiredInformationSlots = new ArrayList<>();
    private List<String> followUpTriggers = new ArrayList<>();
    private String judgeRubric = "";

    public String getCaseId() { return caseId; }
    public void setCaseId(String value) { caseId = value; }
    public String getTitle() { return title; }
    public void setTitle(String value) { title = value; }
    public String getCaseType() { return caseType; }
    public void setCaseType(String value) { caseType = value; }
    public String getInformationLevel() { return informationLevel; }
    public void setInformationLevel(String value) { informationLevel = value; }
    public String getUserInput() { return userInput; }
    public void setUserInput(String value) { userInput = value; }
    public String getSplit() { return split; }
    public void setSplit(String value) { split = value; }
    public String getExecutionMode() { return executionMode; }
    public void setExecutionMode(String value) { executionMode = value; }
    public List<String> getFollowUpInputs() { return followUpInputs; }
    public void setFollowUpInputs(List<String> value) { followUpInputs = value == null ? new ArrayList<>() : value; }
    public String getExpectedEntryService() { return expectedEntryService; }
    public void setExpectedEntryService(String value) { expectedEntryService = value; }
    public String getConclusionType() { return conclusionType; }
    public void setConclusionType(String value) { conclusionType = value; }
    public String getInformationPolicy() { return informationPolicy; }
    public void setInformationPolicy(String value) { informationPolicy = value; }
    public List<String> getExpectedRootCauseKeywords() { return expectedRootCauseKeywords; }
    public void setExpectedRootCauseKeywords(List<String> value) { expectedRootCauseKeywords = list(value); }
    public List<String> getRequiredTools() { return requiredTools; }
    public void setRequiredTools(List<String> value) { requiredTools = list(value); }
    public List<String> getRequiredEvidenceKeywords() { return requiredEvidenceKeywords; }
    public void setRequiredEvidenceKeywords(List<String> value) { requiredEvidenceKeywords = list(value); }
    public List<String> getExpectedQuestions() { return expectedQuestions; }
    public void setExpectedQuestions(List<String> value) { expectedQuestions = list(value); }
    public List<String> getExpectedBoundaries() { return expectedBoundaries; }
    public void setExpectedBoundaries(List<String> value) { expectedBoundaries = list(value); }
    public List<String> getExpectedBehavior() { return expectedBehavior; }
    public void setExpectedBehavior(List<String> value) { expectedBehavior = list(value); }
    public List<String> getForbiddenBehaviors() { return forbiddenBehaviors; }
    public void setForbiddenBehaviors(List<String> value) { forbiddenBehaviors = list(value); }
    public List<String> getRequiredInformationSlots() { return requiredInformationSlots; }
    public void setRequiredInformationSlots(List<String> value) { requiredInformationSlots = list(value); }
    public List<String> getFollowUpTriggers() { return followUpTriggers; }
    public void setFollowUpTriggers(List<String> value) { followUpTriggers = list(value); }
    public String getJudgeRubric() { return judgeRubric; }
    public void setJudgeRubric(String value) { judgeRubric = value; }

    private static List<String> list(List<String> value) {
        return value == null ? new ArrayList<>() : new ArrayList<>(value);
    }
}
