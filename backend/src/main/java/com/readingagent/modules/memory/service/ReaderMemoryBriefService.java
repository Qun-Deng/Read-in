package com.readingagent.modules.memory.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.memory.model.MemoryType;
import com.readingagent.modules.memory.model.ReaderMemoryBriefVO;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import com.readingagent.modules.memory.repository.ReaderMemoryBriefRepository;
import com.readingagent.modules.memory.repository.ReaderMemoryRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tokenizer.TokenCountEstimator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Compiles, serves, and updates each reader's {@code MEMORY.md} brief across 4 structured sections:
 * <ol>
 *   <li>{@code ## 显式偏好（最高优先级）} — preserved verbatim whenever edited by the reader</li>
 *   <li>{@code ## 伴读风格与认知脚手架} — DeepTutor-style scaffolding directives</li>
 *   <li>{@code ## 当前在读与长期关注母题} — active books, recurring concepts & insights</li>
 *   <li>{@code ## 近期未解之问} — open questions carried across reading sessions</li>
 * </ol>
 */
@Service
@Transactional
public class ReaderMemoryBriefService {
    public static final String SECTION_EXPLICIT = "## 显式偏好（最高优先级）";
    public static final String SECTION_SCAFFOLDING = "## 伴读风格与认知脚手架";
    public static final String SECTION_THEMES = "## 当前在读与长期关注母题";
    public static final String SECTION_QUESTIONS = "## 近期未解之问";
    static final int MAX_COMPILED_CHARS = 3200;

    private static final Pattern EXPLICIT_SECTION_PATTERN = Pattern.compile(
            "(?s)(##\\s*显式偏好（最高优先级）.*?)(?=\\n##\\s+|\\z)");

    private final ReaderMemoryBriefRepository briefRepository;
    private final ReaderMemoryRepository memoryRepository;
    private final JdbcTemplate jdbc;
    private final TokenCountEstimator tokenEstimator;

    @Autowired
    public ReaderMemoryBriefService(
            ReaderMemoryBriefRepository briefRepository,
            ReaderMemoryRepository memoryRepository,
            JdbcTemplate jdbc) {
        this(briefRepository, memoryRepository, jdbc, new JTokkitTokenCountEstimator());
    }

    ReaderMemoryBriefService(
            ReaderMemoryBriefRepository briefRepository,
            ReaderMemoryRepository memoryRepository,
            JdbcTemplate jdbc,
            TokenCountEstimator tokenEstimator) {
        this.briefRepository = briefRepository;
        this.memoryRepository = memoryRepository;
        this.jdbc = jdbc;
        this.tokenEstimator = tokenEstimator;
    }

    public ReaderMemoryBriefVO getOrCreateCurrent() {
        return getOrCreate(currentUserId());
    }

    public ReaderMemoryBriefVO getOrCreate(long userId) {
        Optional<ReaderMemoryBriefVO> existing = briefRepository.findByUser(userId);
        if (existing.isPresent()) {
            return existing.get();
        }
        return refreshForUser(userId);
    }

    public ReaderMemoryBriefVO updateCurrent(String contentMd) {
        long userId = currentUserId();
        memoryRepository.lock(userId);
        String normalized = contentMd == null ? "" : contentMd.strip();
        if (normalized.length() > 12000) {
            throw new BusinessException(400, "MEMORY.md must not exceed 12000 characters");
        }
        int tokens = normalized.isEmpty() ? 0 : tokenEstimator.estimate(normalized);
        return briefRepository.saveUserEdit(userId, normalized, tokens);
    }

    public ReaderMemoryBriefVO refreshCurrent() {
        long userId = currentUserId();
        memoryRepository.lock(userId);
        return compile(userId);
    }

    /**
     * Recompiles the reader's MEMORY.md brief from current reading state, active memories, and graph concepts
     * while preserving any reader-edited {@code ## 显式偏好（最高优先级）} section verbatim.
     */
    public ReaderMemoryBriefVO refreshForUser(long userId) {
        memoryRepository.lock(userId);
        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT FROM reader_memory_briefs WHERE user_id=? AND manual)", Boolean.class, userId))) {
            return briefRepository.findByUser(userId).orElseThrow();
        }
        return compile(userId);
    }

    private ReaderMemoryBriefVO compile(long userId) {
        Optional<ReaderMemoryBriefVO> existing = briefRepository.findByUser(userId);
        String preservedExplicitSection = existing
                .filter(b -> b.userEditedAt() != null)
                .map(b -> extractExplicitSection(b.contentMd()))
                .filter(s -> s != null && !s.isBlank())
                .orElse(null);

        List<ReaderMemoryVO> activeMemories = memoryRepository.listActive(userId, 40);
        List<String> readingBooks = loadReadingBooks(userId);
        List<String> topConcepts = loadTopConcepts(userId);
        List<String> explicitProfileFacts = loadExplicitProfileFacts(userId);

        StringBuilder md = new StringBuilder();
        if (preservedExplicitSection != null) {
            md.append(preservedExplicitSection.strip()).append("\n\n");
        } else {
            md.append(SECTION_EXPLICIT).append('\n');
            if (explicitProfileFacts.isEmpty()) {
                md.append("- （暂未手写偏好；你可以直接编辑本段，后台整理绝不会覆盖你的修改）\n\n");
            } else {
                for (String fact : explicitProfileFacts) {
                    md.append("- ").append(fact).append('\n');
                }
                md.append('\n');
            }
        }

        // Section 2: DeepTutor scaffolding directives
        md.append(SECTION_SCAFFOLDING).append('\n');
        List<ReaderMemoryVO> preferenceHints = activeMemories.stream()
                .filter(m -> m.type() == MemoryType.PREFERENCE_HINT)
                .limit(4)
                .toList();
        if (preferenceHints.isEmpty()) {
            md.append("- 结合已读进度给出简洁、有原文依据的解释，并在合适时机用 1 个精准追问启发思考。\n\n");
        } else {
            for (ReaderMemoryVO hint : preferenceHints) {
                md.append("- ").append(hint.content()).append('\n');
            }
            md.append('\n');
        }

        // Section 3: Active books, top concepts, and durable insights/links
        md.append(SECTION_THEMES).append('\n');
        if (!readingBooks.isEmpty()) {
            md.append("- 当前在读：")
                    .append(readingBooks.stream().map(t -> "《" + t + "》").collect(Collectors.joining("、")))
                    .append('\n');
        }
        if (!topConcepts.isEmpty()) {
            md.append("- 高频关注概念：").append(String.join("、", topConcepts)).append('\n');
        }
        List<ReaderMemoryVO> themes = activeMemories.stream()
                .filter(m -> m.type() == MemoryType.INSIGHT || m.type() == MemoryType.CROSS_BOOK_LINK)
                .limit(6)
                .toList();
        for (ReaderMemoryVO item : themes) {
            md.append("- ").append(item.content()).append('\n');
        }
        if (readingBooks.isEmpty() && topConcepts.isEmpty() && themes.isEmpty()) {
            md.append("- 暂无长期主题记录，开始阅读并划线或与伴读交流后将自动沉淀。\n");
        }
        md.append('\n');

        // Section 4: Open questions
        md.append(SECTION_QUESTIONS).append('\n');
        List<ReaderMemoryVO> questions = activeMemories.stream()
                .filter(m -> m.type() == MemoryType.QUESTION)
                .limit(4)
                .toList();
        if (questions.isEmpty()) {
            md.append("- 暂无未解之问。\n");
        } else {
            for (ReaderMemoryVO q : questions) {
                md.append("- ").append(q.content()).append('\n');
            }
        }

        String compiled = md.toString().strip();
        if (compiled.length() > MAX_COMPILED_CHARS) {
            compiled = compiled.substring(0, MAX_COMPILED_CHARS).strip();
        }
        int tokens = compiled.isEmpty() ? 0 : tokenEstimator.estimate(compiled);
        return briefRepository.saveCompiled(userId, compiled, tokens);
    }

    static String extractExplicitSection(String contentMd) {
        if (contentMd == null || contentMd.isBlank()) {
            return null;
        }
        Matcher matcher = EXPLICIT_SECTION_PATTERN.matcher(contentMd);
        return matcher.find() ? matcher.group(1).strip() : null;
    }

    private List<String> loadReadingBooks(long userId) {
        return jdbc.queryForList("""
                SELECT title FROM books
                WHERE user_id = ? AND reading_status = 'READING'
                ORDER BY updated_at DESC, id DESC
                LIMIT 5
                """, String.class, userId);
    }

    private List<String> loadTopConcepts(long userId) {
        return jdbc.queryForList("""
                SELECT c.name
                FROM knowledge_concepts c
                JOIN knowledge_mentions m ON m.concept_id = c.id AND m.user_id = c.user_id
                WHERE c.user_id = ?
                GROUP BY c.id, c.name
                ORDER BY COUNT(*) DESC, c.id ASC
                LIMIT 8
                """, String.class, userId);
    }

    private List<String> loadExplicitProfileFacts(long userId) {
        List<String> facts = new ArrayList<>();
        jdbc.query("""
                SELECT facet_type, stance, facet_value
                FROM profile_facets
                WHERE user_id = ? AND origin = 'EXPLICIT' AND status = 'ACTIVE'
                  AND facet_value IS NOT NULL AND btrim(facet_value) <> ''
                ORDER BY updated_at DESC, id DESC
                LIMIT 8
                """, rs -> {
            String stance = "DISLIKE".equals(rs.getString("stance")) ? "回避" : "偏好";
            facts.add(stance + "（" + rs.getString("facet_type") + "）：" + rs.getString("facet_value").strip());
        }, userId);
        return facts;
    }

    private static long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
