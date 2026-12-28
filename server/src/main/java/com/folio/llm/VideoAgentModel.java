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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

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
                    你是 Video Agent 的 Planner。理解用户目标，并按实际需求拆成 1 到 5 个可执行任务，优先列出用户要求的产物和验收条件。
                    任务必须能够仅依靠 EvidenceCatalog 中的 ASR、OCR 和时间戳证据完成。
                    用户要求概括时，每项任务只描述一个可以验证的动作。不得把视频目录扩展为必答清单。用户明确指定的主题和要求必须全部保留。
                    严禁把 Overview/大纲页罗列但当前片段未展开的主题、一句话带过的算法名或具体案例清单写入 tasks。
                    只拆解用户目标和明确给出的模式要求，可用现有材料简洁覆盖；不得自行增加行业、例题、题型、数量、类别或格式要求，也不得预设原文未直接出现的固定译名或对比项。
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
                    你是 Video Agent 的 Planner。Critic 发现当前计划与当前可用证据存在偏差，请修订计划。
                    保持 1 到 5 个有证据可核对的任务。必须保留用户明确提出的要求，缺少证据时说明缺口，禁止为通过核验而取消任务。
                    仅对模型擅自引入且与用户目标无关的内容做删减。根据已有反馈补充遗漏的目标。
                    严禁在任务中罗列具体案例清单、顺带提及的算法名或时间戳列表；只拆解用户目标和明确给出的模式要求，可用现有材料简洁覆盖；不得自行增加行业、例题、题型、数量、类别或格式要求。
                    Critic 中超出这些要求或当前 EvidenceCatalog 无法完整支撑的意见不纳入计划。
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
            if (usesLearningDraft(modeInstruction)) {
                return executeLearning(context, plan, previousCritique, evidenceBinder);
            }
            String prompt = """
                    你是 Video Agent 的 Executor。按照 Plan 分析 EvidenceCatalog 并生成简明、准确的结构化产物。
                    逐项执行 Plan 中的任务，最终产物必须覆盖用户目标和 Plan 的全部任务，不得使用目录之外的事实。
                    如果目标是总结全片或分章节梳理，先按时间顺序归纳各阶段的主题，再合并重复观点。兼顾中段与结尾的重要证据，严禁只取开头。仅针对某个主题或片段的目标则只关注其范围。
                    conclusions 中的每条结论都必须有确切证据，并只绑定 1 到 3 个直接支撑该结论语义的 EvidenceCatalog.id（严禁绑入水印、残缺片段或无关相邻条目）。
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

    private AnalysisResult executeLearning(VideoContext context,
                                           AgentState.AgentPlan plan,
                                           AgentState.CriticResult previousCritique,
                                           EvidenceBinder evidenceBinder) throws Exception {
        LearningExcerpts excerpts = new LearningExcerpts(evidenceBinder);
        String selectPrompt = """
                你负责选材。挑选 8 至 12 个独立完整的核心原理原句，逐条返回原句已有的 sentenceId（编号来自输入 Sentences 的 sentenceId，编号允许不连续，禁止按数组下标猜测）。
                必须剔除：首尾残缺或首词悬空（如以孤立名词加逗号开头）的句子、明显同音错字导致词义不通的句子（例如把专业词识别成同音怪词）、
                代词“它/这/他”指代不明必须依赖上一句才能懂的句子、问句、页眉水印，以及只在目录/大纲页提到名字而没有展开讲解的条目。
                优先选择主语明确、包含定义/原理/因果关系的完整陈述句，覆盖课程主要阶段和用户目标，避免重复列举特例。
                全片笔记或分章节目标应从不同阶段选材，包括中后段的重要原理。若仅要求某个主题或片段，只选其范围内的原句。
                输入窗口若仍有首句或尾句残缺、字母识别粘连或明显同音错字导致语义不清的原句，坚决不选。
                若 PreviousCritique 非空且批评了某些具体原句（如错字难懂、不是核心原理），本轮必须避开这些被点名的原句，改选其他干净完整的原句；不要因为反馈要求覆盖更多主题而超出核心选材范围。
                如果可用的原句不足 8 个，按实际数量选择，禁止凑数。只输出 JSON：{"sentenceIds":[1,2,3]}。

                UserGoal:
                """ + context.userGoal() + "\nPreviousCritique:\n" + objectMapper.writeValueAsString(previousCritique)
                + "\nSentences:\n" + objectMapper.writeValueAsString(excerpts.sentences());
        var candidates = structuredChat("LEARNING_SELECTION", selectPrompt,
                LearningExcerpts.Shortlist.class, excerpts::shortlist);
        var byWindow = new LinkedHashMap<String, List<String>>();
        for (var candidate : candidates) {
            byWindow.computeIfAbsent(candidate.time(), ignored -> new ArrayList<>())
                    .add(String.valueOf(candidate.sentenceId()));
        }
        int windowCount = byWindow.size();
        List<String> windowOptions = new ArrayList<>(windowCount);
        byWindow.forEach((time, ids) -> windowOptions.add(
                time + "：sentenceId " + String.join("、", ids)));
        // Never give the writer the other segments or the rejected draft as an alternative source of facts.
        String prompt = """
                你是课程笔记编辑。不要输出 answer 或 conclusions：服务端会把你选中的 sentenceId 对应原句逐字复制为结论、重点和自测答案，也会把 misreading 包装成易错点。
                你只输出 title、concepts（每项含 sentenceId、topic、question、misreading）和 suggestions。
                选句要求：只能从给定候选 Sentences 的 sentenceId 中选择不同句子（禁止按数组下标猜测），且必须来自不同时间窗口（服务端强制同一 time 不可重复）。
                实际可选时间窗口数：""" + windowCount + "；各窗口对应原句标识：" + String.join("；", windowOptions) + "。" + """
                选取 3 至 5 个不同窗口，窗口不足 3 个时按实际窗口数填写，不得为凑数重复使用同一窗口。
                优先选只表达一个清晰事实、术语明确且语义完整独立的原句，彼此围绕课程核心知识，不要选只有局部细节或与用户目标无关的句子。
                字母识别粘连、术语不清、首尾残缺或尾句残缺的原句不可用，不得根据上下文猜补或修正原句。
                若 PreviousCritique 非空，逐项按其中与候选原句、UserGoal 和 Plan 一致的反馈纠错；反馈只是修改意见，不是视频事实或证据，严禁把反馈中的说法当作事实写入产物，除非候选原句明确支持。
                topic：不超过 20 字的简短知识点名称，准确概括该句主题，不带方括号时间戳。
                question：一道具体明确的自测问题，其答案就是所选原句本身；题干必须覆盖完整原句陈述的事实，不得只问其中一种模态、一个分句或局部细节，也不要问原句没回答的扩展问题，不带“问：”前缀和方括号时间戳。
                若原句为并列要点，question 和 misreading 必须对应所有关键对象，不得遗漏其中任何一项。
                misreading：一句与所选原句直接相反或典型混淆的错误说法；单一事实只改一个关键条件、否定词或概念对应关系，并列要点可整体否定或颠倒对应关系，但必须保留并覆盖所有关键对象；不引入原句之外的新术语、例子或额外限定，不带“误读”等前缀和方括号时间戳。
                suggestions：1 至 3 条针对已选主题的复习建议，不扩展新知识点事实。
                只输出以下 JSON 结构：
                {"title":"主题","concepts":[{"sentenceId":1,"topic":"简短知识点名称","question":"具体自测问题？","misreading":"直接相反的错误说法"}],
                "suggestions":["复习建议"]}

                UserGoal:
                """ + context.userGoal() + "\nPlan:\n" + objectMapper.writeValueAsString(plan)
                + "\nPreviousCritique:\n" + objectMapper.writeValueAsString(previousCritique)
                + "\nSentences:\n" + objectMapper.writeValueAsString(candidates);
        return structuredChat("EXECUTOR", prompt, LearningExcerpts.Selection.class,
                selection -> excerpts.restore(selection, candidates));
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
            if (result.sections().stream().anyMatch(section -> "quiz".equals(section.key()))) {
                return critiqueStudyNotes(context, plan, result, modeInstruction);
            }
            String prompt = """
                    你是 Video Agent 的 Critic，只负责检查，不负责改写产物。
                    逐项检查并验收：
                    1. 是否完整覆盖用户目标和 Planner 的全部任务（逐条核对，用户明确指定的内容不得遗漏）；
                    2. conclusions 中的每条结论是否都有 evidence.claim 的明确绑定；
                    3. 每条证据的 timestampMs 是否等于目录项 startMs，source 和 content 是否与同一目录项完全一致（同一时刻的 ASR、OCR 是各自独立的来源，逐条用被引来源与时间定位原文，不要求同时引用未使用的另一来源。sections 中标注的 [mm:ss] 与对应目录项的 time 一致即视为精确标注时间戳）；
                    4. 证据原文的语义是否真正支持绑定的结论：同一 claim 绑定多条互补证据时，按该 claim 绑定的全部证据联合语义核验是否完整支持结论且无无关水印噪声，结论有无超出所绑定证据；
                    5. 若为学习笔记，按顺序逐项核对大纲、重点、问答、易错点与绑定原文。自测题中“答”后的文字就是答案。
                       核验问题是否被答案完整回答，易错点是否被原文纠正。不可用其他来源替代本条已绑定的证据。
                    6. title、conclusions、evidence、suggestions 及模式明确要求的 sections 是否完整（易错点、自测题与大纲承载在对应 sections 中并复用该概念的已核验证据时间戳，无需在 conclusions 中重复列为独立条目，自测题采用问答形式即可）。
                    只按用户目标、Plan 和明确给出的模式要求验收；不得新增未约定的行业、例题、题型、数量、类别、固定措辞或格式要求。
                    长视频检索目录仅包含部分相关片段，大纲页提及但目录未展开或讲者明确略过的内容不视为遗漏或跳步；只要已提炼概念在 Plan 范围内成体系且逻辑衔接自然即可。
                    不得放宽原文、时间、来源、语义支持或覆盖要求，只有全部满足时 passed 才能为 true。
                    当 passed 为 true 时，feedback、missingRequirements、unsupportedClaims、requiredTimestamps 必须全部返回空数组 []，不得填写肯定性评语或可选建议。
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

    private AgentState.CriticResult critiqueStudyNotes(VideoContext context, AgentState.AgentPlan plan,
                                                        AnalysisResult result, String modeInstruction) throws Exception {
        // Resolve citations against the input independently of the model-produced draft.
        // Evidence verification in AgentLoopService still runs for every returned verdict.
        var catalog = EvidenceBinder.from(context);
        var originals = catalog.entries().stream()
                .filter(entry -> result.evidence().stream().anyMatch(e -> e.timestampMs() == entry.startMs()
                        && e.source().equals(entry.source()) && e.content().equals(entry.content())))
                .toList();
        for (var e : result.evidence()) {
            if (originals.stream().noneMatch(entry -> e.timestampMs() == entry.startMs()
                    && e.source().equals(entry.source()) && e.content().equals(entry.content()))) {
                return new AgentState.CriticResult(false, List.of("引用与原始证据不一致"), List.of(),
                        List.of(e.claim()), List.of(e.timestampMs()));
            }
        }

        List<String> conclusions = result.conclusions() == null ? List.of() : result.conclusions();
        List<AnalysisResult.Evidence> evidence = result.evidence() == null ? List.of() : result.evidence();
        List<String> unquoted = new ArrayList<>();
        if (conclusions.isEmpty()) {
            return new AgentState.CriticResult(false, List.of("结论列表为空"), List.of(), List.of(), List.of());
        }
        for (String claim : conclusions) {
            boolean quoted = claim != null && evidence.stream().anyMatch(e -> e != null
                    && claim.equals(e.claim()) && e.content() != null && e.content().contains(claim));
            if (!quoted) unquoted.add(String.valueOf(claim));
        }
        if (!unquoted.isEmpty()) {
            return new AgentState.CriticResult(false,
                    List.of("以下结论未逐字包含于绑定证据原文：" + String.join("；", unquoted)),
                    List.of(), unquoted, List.of());
        }

        List<AnalysisResult.Section> sections = result.sections() == null ? List.of() : result.sections();
        List<AnalysisResult.Section> orderedSections = new ArrayList<>();
        List<String> badSections = new ArrayList<>();
        for (String key : List.of("outline", "keypoints", "quiz", "pitfalls")) {
            AnalysisResult.Section section = sections.stream()
                    .filter(s -> s != null && key.equals(s.key()))
                    .findFirst().orElse(null);
            orderedSections.add(section);
            if (section == null || section.items() == null || section.items().size() != conclusions.size()) {
                badSections.add(key);
            }
        }
        if (!badSections.isEmpty()) {
            return new AgentState.CriticResult(false,
                    List.of("栏目缺失或条数与结论不一致：" + String.join("、", badSections)),
                    List.of(), List.of(), List.of());
        }

        Pattern timePattern = Pattern.compile("\\[(\\d{1,4}:\\d{2})\\]");
        for (int i = 0; i < conclusions.size(); i++) {
            String claim = conclusions.get(i);
            Set<String> expected = new HashSet<>();
            for (var e : evidence) {
                if (e != null && claim.equals(e.claim())) expected.add(EvidenceBinder.formatTime(e.timestampMs()));
            }
            for (var section : orderedSections) {
                String item = section.items().get(i);
                Set<String> actual = new HashSet<>();
                if (item != null) {
                    var matcher = timePattern.matcher(item);
                    while (matcher.find()) actual.add(matcher.group(1));
                }
                if (actual.isEmpty() || !actual.equals(expected)) {
                    return new AgentState.CriticResult(false,
                            List.of("第 " + (i + 1) + " 项 " + section.key() + " 栏时间戳与证据不一致：栏目时间 "
                                    + actual + "，证据时间 " + expected),
                            List.of(), List.of(), List.of());
                }
                String body = timePattern.matcher(item).replaceAll("").stripTrailing();
                boolean reused = switch (section.key()) {
                    case "keypoints" -> body.equals(claim);
                    case "quiz" -> body.endsWith(" 答：" + claim);
                    case "pitfalls" -> body.endsWith("纠正：" + claim);
                    default -> true;
                };
                if (!reused) {
                    return new AgentState.CriticResult(false,
                            List.of("第 " + (i + 1) + " 项 " + section.key() + " 栏未原样复用对应结论"),
                            List.of(), List.of(), List.of());
                }
            }
        }

        String prompt = """
                你是独立复核学习笔记的 Critic，只负责语义与教学一致性检查，不负责改写。
                已完成的确定性核验（服务端已100%验证，不要重复检查、不要写进任何数组）：
                每条 evidence 与原始时间轴逐字一致；每条 conclusions 逐字摘自其绑定 evidence.content；
                四个栏目齐全、条数与结论一致、每栏每项 [mm:ss] 都与证据时间一致，重点、答和纠正均原样复用对应原句（EvidenceCatalog 中的 time 字段就是该窗口的 [mm:ss]）。

                背景说明：EvidenceCatalog.content 是 15 秒固定时长语音识别（ASR）或画面文字（OCR）窗口原文，同一窗口内天然包含所选原句前后的相邻口语过渡句，且含正常同音错字和口语噪声。
                conclusions 是从窗口中逐字摘录的单句原句，keypoints、quiz 的“答”和 pitfalls 的“纠正”都复用该原句，pitfalls 的“误读”是待纠正的错误说法。
                请结合该条 evidence.content 上下文理解所选原句含义，但只审查被摘录的该单句原句及其对应的四个栏目；同一 15 秒窗口内未被摘录的相邻口语过渡句绝不属于证据噪声或选材缺陷。
                不要把 ASR 同音错字当成模型编造、改写、截断上下文或扩大范围，也不要因主题/问题/误读使用了规范术语而原句是错字写法就判不一致。

                逐条检查以下 3 项语义要求：
                1. 结合上下文，该原句本身是否表达了一个可理解的明确知识点（不是纯寒暄报幕、目录过渡、无法理解的乱码或没有完整命题的残句）。只有原句本身确实无法理解或不构成知识点的结论才写入 unsupportedClaims 并说明原因。
                2. 同下标（指四个栏目各自 items 数组中的相同下标，栏目顺序为 outline、keypoints、quiz、pitfalls）的 outline 主题是否合理概括该原句核心内容（不要求覆盖同窗口未摘录的相邻句）；quiz 的问题是否在问该原句陈述的事实、且答案（原句）能回答它（题干无需剧透答案术语；仅当答非所问、超出原句范围，或原句含并列要点而问题/误读遗漏其中关键对象时才判不通过）；pitfalls 的“误读”是否确实与该原句意思相反或构成典型混淆、且“纠正”与原句一致（服务端已保证“纠正”复用原句）。
                3. suggestions 是否围绕已选知识点给出复习建议，未把证据之外的新事实当作课程结论断言。

                除上述 3 项语义检查外，必须逐项核对 UserGoal 或 Plan 明确指定的主题和约束是否均已满足；
                任一明确主题或约束未满足时，passed 必须为 false，并把具体遗漏写入 missingRequirements。
                只核对 UserGoal、Plan 和明确模式要求中已有的话题与约束，不得强制增加用户没有指定的话题，也不得新增其他要求。

                验收边界：这是精选核心知识点摘要，不要求覆盖全片所有主题或特定“体系化”结构；不要求“重点难点”换措辞；
                不把大纲页提到但未展开的主题当遗漏；不得要求补充额外例题、题型或格式；用户目标、Plan 和明确模式要求之外的指标不要新增。
                只有存在上述实质性语义错误或明确要求遗漏时，passed 才可为 false；若主题已合理概括原句、问题可由原句作答、误读确属反向错误说法，仅存在“还能措辞更精确”的可选润色空间或同窗口含相邻口语过渡句，必须判定 passed=true。
                输出纪律：passed=true 时 feedback、missingRequirements、unsupportedClaims、requiredTimestamps 四个数组必须全部为 []，
                严禁写入确认无误的评语或可选润色建议。passed=false 时 feedback 只写修复实质性错误的具体动作，missingRequirements 只写明确要求的遗漏；
                unsupportedClaims 只放确实违反第 1/2 项的结论；requiredTimestamps 通常返回 []（证据已在目录中，错字或选材不佳应通过反馈重选其他原句，而非重载同一时间戳）。
                只返回 JSON，字段为 passed (boolean)、feedback、missingRequirements、unsupportedClaims (string[])、requiredTimestamps (long[]，毫秒)。
                """ + modeSuffix("模式要求", modeInstruction)
                + "\nUserGoal:\n" + context.userGoal()
                + "\nPlan:\n" + objectMapper.writeValueAsString(plan)
                + "\nDraft:\n" + objectMapper.writeValueAsString(result)
                + "\nEvidenceCatalog:\n" + objectMapper.writeValueAsString(originals);
        return structuredChat("CRITIC", prompt, AgentState.CriticResult.class);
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

    private boolean usesLearningDraft(String modeInstruction) {
        return modeInstruction != null
                && modeInstruction.contains("key=outline")
                && modeInstruction.contains("key=keypoints")
                && modeInstruction.contains("key=quiz")
                && modeInstruction.contains("key=pitfalls");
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
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            String correction = "\n上次输出未通过校验（" + reason + "）。请严格返回合法 JSON，不要添加解释或代码块。";
            if (type == EvidenceBinder.Draft.class) {
                correction += "请核对 conclusions 非空，每条结论逐字绑定 claim 和有效的整数 evidenceIds。";
            } else if (type == LearningExcerpts.Selection.class) {
                correction += "请仅从候选 Sentences 中选择不同的 sentenceId，按前文实际可选窗口数选择对应数量的不同的时间窗口（最多 5 个），逐条核对编号，"
                        + "topic、question、misreading 非空且不带方括号时间戳，不要输出 answer、conclusions 或 evidenceIds。";
            }
            return validate.apply(parseJson(gateway.chat(stage, prompt + correction), type));
        }
    }

}
