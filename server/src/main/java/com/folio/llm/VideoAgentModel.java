package com.folio.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.folio.dto.AgentState;
import com.folio.dto.AnalysisResult;
import com.folio.dto.ModeClassification;
import com.folio.dto.VideoChunk;
import com.folio.dto.VideoContext;
import com.folio.dto.VideoRetrievalIntent;
import com.folio.service.AgentTelemetry;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Function;

/**
 * Video Agent 各角色的模型能力：Planner、检索规划、意图路由、片段摘要、Executor、Critic。
 * 这里只负责 Prompt 与结构化解析，调用细节（超时、重试、用量）交给 {@link LlmGateway}。
 */
@Component
public class VideoAgentModel {

    private final LlmGateway gateway;
    private final ObjectMapper objectMapper;
    private final AgentTelemetry telemetry;

    public VideoAgentModel(LlmGateway gateway, ObjectMapper objectMapper, AgentTelemetry telemetry) {
        this.gateway = gateway;
        this.objectMapper = objectMapper;
        this.telemetry = telemetry;
    }

    /** 兼容旧调用方：无模式指令时使用通用规划要求。 */
    public AgentState.AgentPlan plan(VideoContext context) {
        return plan(context, "");
    }

    public AgentState.AgentPlan plan(VideoContext context, String modeInstruction) {
        try {
            String prompt = """
                    你是 Video Agent 的 Planner。理解用户目标，并拆成 1 到 5 个可执行任务。
                    任务必须能够仅依靠 EvidenceCatalog 中的 ASR、OCR 和时间戳证据完成。
                    只拆解用户目标和明确给出的模式要求，可用现有材料简洁覆盖；不得自行增加行业、例题、题型、数量、类别或格式要求。
                    任务按执行顺序排列，每项只描述一个可验证的分析动作。
                    只返回 JSON：
                    {
                      "understoodGoal": "对用户目标的明确理解",
                      "tasks": ["任务1", "任务2", "任务3"]
                    }
                    UserGoal:
                    """ + context.userGoal() + """

                    EvidenceCatalog:
                    """ + EvidenceBinder.from(context).toJson(objectMapper)
                    + modeSuffix("本次分析模式的额外拆解要求：", modeInstruction);
            return structuredChat("PLANNER", prompt, AgentState.AgentPlan.class);
        } catch (Exception e) {
            throw new IllegalStateException("Agent 任务规划失败", e);
        }
    }

    public AgentState.AgentPlan replan(VideoContext context,
                                       AgentState.AgentPlan currentPlan,
                                       AgentState.CriticResult critique) {
        return replan(context, currentPlan, critique, "");
    }

    public AgentState.AgentPlan replan(VideoContext context,
                                       AgentState.AgentPlan currentPlan,
                                       AgentState.CriticResult critique,
                                       String modeInstruction) {
        try {
            String prompt = """
                    你是 Video Agent 的 Planner。Critic 发现当前计划遗漏了用户要求，请修订计划。
                    保留仍然有效的任务，只补充或调整遗漏部分，最终保持 1 到 5 个有序、可验证的任务。
                    任务必须能够仅依靠 EvidenceCatalog 中的 ASR、OCR 和时间戳证据完成。
                    只拆解用户目标和明确给出的模式要求，可用现有材料简洁覆盖；不得自行增加行业、例题、题型、数量、类别或格式要求。
                    Critic 中超出这些要求的意见不纳入计划。
                    只返回 JSON：
                    {
                      "understoodGoal": "修订后对用户目标的明确理解",
                      "tasks": ["任务1", "任务2", "任务3"]
                    }
                    CurrentPlan:
                    """ + objectMapper.writeValueAsString(currentPlan) + """

                    Critic:
                    """ + objectMapper.writeValueAsString(critique) + """

                    UserGoal:
                    """ + context.userGoal() + """

                    EvidenceCatalog:
                    """ + EvidenceBinder.from(context).toJson(objectMapper)
                    + modeSuffix("本次分析模式的额外拆解要求：", modeInstruction);
            return structuredChat("REPLANNER", prompt, AgentState.AgentPlan.class);
        } catch (Exception e) {
            throw new IllegalStateException("Agent 任务重规划失败", e);
        }
    }

    public AgentState.AgentPlan repairPlan(VideoContext context,
                                           AgentState.AgentPlan invalidPlan) {
        return repairPlan(context, invalidPlan, "");
    }

    public AgentState.AgentPlan repairPlan(VideoContext context,
                                           AgentState.AgentPlan invalidPlan,
                                           String modeInstruction) {
        try {
            String prompt = """
                    你是 Video Agent 的 Planner。上一份计划 JSON 可以解析，但业务结构不完整。
                    请补全目标理解，并输出 1 到 5 个非空、按顺序执行、可由当前 EvidenceCatalog 验证的任务。
                    只覆盖用户目标和明确给出的模式要求，不得自行增加行业、例题、题型、数量、类别或格式要求。
                    只返回 JSON：
                    {
                      "understoodGoal": "对用户目标的明确理解",
                      "tasks": ["任务1", "任务2"]
                    }
                    InvalidPlan:
                    """ + objectMapper.writeValueAsString(invalidPlan) + """

                    UserGoal:
                    """ + context.userGoal() + """

                    EvidenceCatalog:
                    """ + EvidenceBinder.from(context).toJson(objectMapper)
                    + modeSuffix("本次分析模式的额外拆解要求：", modeInstruction);
            return structuredChat("PLANNER_REPAIR", prompt, AgentState.AgentPlan.class);
        } catch (Exception e) {
            throw new IllegalStateException("Agent 任务计划修复失败", e);
        }
    }

    public VideoRetrievalIntent planRetrieval(String goal) {
        try {
            String prompt = """
                    你是 Video Agent 的检索规划器。把用户目标改写成适合检索长视频证据的查询。
                    semanticQuery 用于检索语音、摘要和上下文语义。
                    keywords 保留人物、概念、事件和专有名词。
                    visualKeywords 只保留可能出现在字幕、PPT、代码或画面文字中的词；没有则返回空数组。
                    不回答用户问题，只返回 JSON：
                    {
                      "semanticQuery": "完整、明确的检索语句",
                      "keywords": ["关键词"],
                      "visualKeywords": ["画面文字关键词"]
                    }
                    用户目标：
                    """ + goal;
            return structuredChat("RETRIEVAL_PLANNER", prompt, VideoRetrievalIntent.class);
        } catch (Exception e) {
            throw new IllegalStateException("视频检索目标拆解失败", e);
        }
    }

    /**
     * 意图路由分类:仅凭用户的分析目标文本,判断最合适的分析模式。
     *
     * <p>返回的是{@link ModeClassification 原始字符串结果}而非枚举,把"模型可能返回非法值"
     * 的不确定性交给上层 {@code ModeRouter} 宽松解析并兜底;本方法只负责发起一次结构化对话。
     * 分类失败时按既有惯例抛出 {@link IllegalStateException},由调用方决定是否回退。
     */
    public ModeClassification classifyMode(String goal) {
        try {
            String prompt = """
                    你是 Video Agent 的意图路由器。根据用户的分析目标,判断最适合的分析模式。
                    可选模式(mode 字段必须原样返回下列英文名之一):
                    - GENERAL:通用理解,产出结论、时间戳证据与建议。适合宽泛的"看懂/总结这个视频"。
                    - LEARNING:学习复习,产出知识点大纲、重点难点、自测题、易错点。适合"学习/复习/做笔记/讲解知识点"。
                    - REVIEW:内容审查,产出逻辑漏洞、夸大表述、遗漏点、存疑结论。适合"审查/找问题/挑错/核查观点是否站得住"。
                    - CREATION:内容创作,产出爆点片段、备选标题、简介、口播脚本。适合"剪辑/做短视频/写文案/二次创作"。
                    判断依据是用户目标的真实意图,而非字面关键词;无法明确归类时一律返回 GENERAL。
                    只返回 JSON:
                    {
                      "mode": "GENERAL",
                      "reason": "一句话说明为什么选这个模式,不超过 40 字"
                    }
                    用户目标:
                    """ + goal;
            return structuredChat("MODE_ROUTER", prompt, ModeClassification.class);
        } catch (Exception e) {
            throw new IllegalStateException("意图路由分类失败", e);
        }
    }

    public VideoChunk.ChunkSummary summarizeChunk(List<VideoContext.VideoSegment> segments) {
        try {
            String prompt = """
                    压缩以下五分钟视频片段，保留人物、事件、观点、结论以及重要 OCR 信息。
                    只返回 JSON：
                    {
                      "segmentSummary": "不超过 200 字的片段摘要，必须是字符串",
                      "keywords": ["关键词1", "关键词2", "关键词3"]
                    }
                    字段类型必须严格匹配：segmentSummary 为字符串，keywords 为字符串数组。
                    EvidenceCatalog：
                    """ + EvidenceBinder.fromSegments(segments).toJson(objectMapper);
            return structuredChat("CHUNK_SUMMARY", prompt, VideoChunk.ChunkSummary.class);
        } catch (Exception e) {
            throw new IllegalStateException("视频片段摘要失败", e);
        }
    }

    /** 兼容旧调用方：无模式指令时使用通用执行要求。 */
    public AnalysisResult execute(VideoContext context,
                                  AgentState.AgentPlan plan,
                                  AgentState.CriticResult previousCritique) {
        return execute(context, plan, previousCritique, "");
    }

    public AnalysisResult execute(VideoContext context,
                                  AgentState.AgentPlan plan,
                                  AgentState.CriticResult previousCritique,
                                  String modeInstruction) {
        try {
            EvidenceBinder evidenceBinder = EvidenceBinder.from(context);
            String prompt = """
                    你是 Video Agent 的 Executor。按照 Plan 分析 EvidenceCatalog 并生成简明、准确的结构化产物。
                    逐项执行 Plan 中的任务，最终产物必须覆盖用户目标和 Plan 的全部任务，不得使用目录之外的事实。
                    conclusions 中的每条结论都必须有确切证据，并至少绑定一个 EvidenceCatalog.id。
                    evidence.claim 必须原样复制它所支持的 conclusion，evidenceIds 只能填写目录中真实支持该结论的整数 ID。
                    不得编写或改写证据原文，不得填写时间戳或来源；服务端会根据 ID 还原原文、startMs 和来源。
                    如果存在 Critic 反馈，只修正其中与用户目标、Plan 或模式要求一致的问题，并保留已经核验通过的结论和证据绑定。

                    只返回 JSON：
                    {
                      "title": "产物标题",
                      "conclusions": ["结论"],
                      "evidence": [
                        {"claim": "与 conclusions 完全相同的结论", "evidenceIds": [1, 2]}
                      ],
                      "suggestions": ["建议"]
                    }

                    Plan:
                    """ + objectMapper.writeValueAsString(plan) + """

                    PreviousCritique:
                    """ + objectMapper.writeValueAsString(previousCritique) + """

                    UserGoal:
                    """ + context.userGoal() + """

                    EvidenceCatalog:
                    """ + evidenceBinder.toJson(objectMapper)
                    + executeSuffix(modeInstruction);
            return structuredChat("EXECUTOR", prompt, EvidenceBinder.Draft.class, evidenceBinder::restore);
        } catch (Exception e) {
            throw new IllegalStateException("Agent 执行失败", e);
        }
    }

    /** 兼容旧调用方：无模式指令时使用通用校验要求。 */
    public AgentState.CriticResult critique(VideoContext context,
                                            AgentState.AgentPlan plan,
                                            AnalysisResult result) {
        return critique(context, plan, result, "");
    }

    public AgentState.CriticResult critique(VideoContext context,
                                            AgentState.AgentPlan plan,
                                            AnalysisResult result,
                                            String modeInstruction) {
        try {
            String prompt = """
                    你是 Video Agent 的 Critic，只负责检查，不负责改写产物。
                    逐项检查并验收：
                    1. 是否完整覆盖用户目标和 Planner 的全部任务；
                    2. conclusions 中的每条结论是否都有 evidence.claim 的明确绑定；
                    3. 每条证据的 timestampMs 是否等于目录项 startMs，source 和 content 是否与同一目录项完全一致；
                    4. 证据原文的语义是否真正支持绑定的结论，结论有无超出证据；
                    5. title、conclusions、evidence、suggestions 及模式明确要求的 sections 是否完整。
                    只按用户目标、Plan 和明确给出的模式要求验收；不得新增未约定的行业、例题、题型、数量、类别、固定措辞或格式要求。
                    不得放宽原文、时间、来源、语义支持或覆盖要求，只有全部满足时 passed 才能为 true。
                    feedback 只填写能够基于当前 EvidenceCatalog 直接重写的修改动作，便于 Executor 逐项纠错。
                    missingRequirements 填写未覆盖的用户目标或 Planner 任务。
                    unsupportedClaims 填写当前 EvidenceCatalog 无法支持、需要重新检索证据的结论。
                    requiredTimestamps 只填写需要定向加载原始证据的时间戳；无需补充证据时返回空数组。
                    只返回 JSON：
                    {
                      "passed": false,
                      "feedback": ["具体修改建议"],
                      "missingRequirements": ["遗漏要求"],
                      "unsupportedClaims": ["无证据结论"],
                      "requiredTimestamps": [120000]
                    }

                    Plan:
                    """ + objectMapper.writeValueAsString(plan) + """

                    Draft:
                    """ + objectMapper.writeValueAsString(result) + """

                    UserGoal:
                    """ + context.userGoal() + """

                    EvidenceCatalog:
                    """ + EvidenceBinder.from(context).toJson(objectMapper)
                    + modeSuffix("本次审查模式的额外校验要求：", modeInstruction);
            return structuredChat("CRITIC", prompt, AgentState.CriticResult.class);
        } catch (Exception e) {
            throw new IllegalStateException("Critic 校验失败", e);
        }
    }

    /** 通用模式指令后缀：指令为空时不追加模式要求。 */
    private String modeSuffix(String prefix, String modeInstruction) {
        return (modeInstruction == null || modeInstruction.isBlank())
                ? ""
                : "\n\n" + prefix + modeInstruction;
    }

    /** Executor 专用后缀：保留模式化 sections，同时沿用证据 ID 绑定。 */
    private String executeSuffix(String modeInstruction) {
        if (modeInstruction == null || modeInstruction.isBlank()) return "";
        String learningConstraint = isLearningMode(modeInstruction)
                ? "\n学习模式只写 3 到 5 条有确切证据的核心结论，不额外扩写行业例题或题型。"
                : "";
        return "\n\n本次分析模式的额外产物要求：" + modeInstruction
                + learningConstraint
                + "\n在返回的 JSON 中额外包含一个 \"sections\" 数组,每个元素形如 "
                + "{\"key\": \"英文标识\", \"title\": \"面向用户的标题\", \"items\": [\"要点\"]};"
                + "仍需保留 title、conclusions、evidence、suggestions，证据仍只填写 claim 和 evidenceIds。"
                + "所有段落须简明并基于目录；要求自测题时每题必须附答案，证据句须能由所绑定的目录项定位；"
                + "不得擅自增加行业、例题、题型、数量或类别要求。";
    }

    private boolean isLearningMode(String modeInstruction) {
        return modeInstruction.contains("学习") || modeInstruction.contains("key=quiz");
    }

    private <T> T parseJson(String response, Class<T> type) throws Exception {
        if (response == null || response.isBlank()) {
            throw new IllegalStateException("模型返回空响应");
        }
        String json = response
                .replace("```json", "")
                .replace("```", "")
                .trim();
        int start = json.indexOf('{');
        int end = json.lastIndexOf('}');
        if (start < 0 || end <= start) throw new IllegalStateException("模型未返回 JSON 对象");
        json = json.substring(start, end + 1);
        return objectMapper.readValue(json, type);
    }

    private <T> T structuredChat(String stage, String prompt, Class<T> type) throws Exception {
        return structuredChat(stage, prompt, type, Function.identity());
    }

    private <T, R> R structuredChat(String stage, String prompt, Class<T> type, Function<T, R> validate)
            throws Exception {
        String response = gateway.chat(stage, prompt);
        try {
            return validate.apply(parseJson(response, type));
        } catch (Exception e) {
            telemetry.incrementCurrent("structuredOutputRetries", 1);
            String correction = "\n请严格返回合法 JSON，不要添加解释或代码块。";
            if (type == EvidenceBinder.Draft.class) {
                correction += "请核对 conclusions 非空，每条结论逐字绑定 claim 和有效的整数 evidenceIds。";
            }
            return validate.apply(parseJson(gateway.chat(stage, prompt + correction), type));
        }
    }

}
