package com.example.workbench.memory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ConversationMemory {

    public static final String CONVERSATION_ID = "conversationId";

    private final Duration ttl;
    private final int maxEntries;
    private final LongSupplier nanoClock;
    private final Map<String, Entry> conversations = new ConcurrentHashMap<>();

    /** 兼容直接构造的测试与工具代码；线上使用带配置的构造器。 */
    public ConversationMemory() {
        this(Duration.ofHours(2), 1000, System::nanoTime);
    }

    @Autowired
    public ConversationMemory(
            @Value("${workbench.memory.conversation-ttl:PT2H}") Duration ttl,
            @Value("${workbench.memory.conversation-max-entries:1000}") int maxEntries
    ) {
        this(ttl, maxEntries, System::nanoTime);
    }

    ConversationMemory(Duration ttl, int maxEntries, LongSupplier nanoClock) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("conversation ttl must be positive");
        }
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("conversation maxEntries must be positive");
        }
        this.ttl = ttl;
        this.maxEntries = maxEntries;
        this.nanoClock = nanoClock;
    }

    public List<ChatMessage> get(String conversationId) {
        Entry entry = liveEntry(conversationId);
        if (entry == null) {
            return List.of();
        }
        synchronized (entry.messages) {
            return List.copyOf(entry.messages);
        }
    }

    /**
     * 返回最近若干个完整对话轮次的消息。
     *
     * @param conversationId 会话标识
     * @param maxRounds 最大轮次数
     * @return 按时间正序排列的最近消息副本
     */
    public List<ChatMessage> recent(String conversationId, int maxRounds) {
        Entry entry = liveEntry(conversationId);
        if (entry == null) {
            return List.of();
        }
        synchronized (entry.messages) {
            int maxMessages = Math.max(0, maxRounds) * 2;
            int fromIndex = Math.max(0, entry.messages.size() - maxMessages);
            return List.copyOf(entry.messages.subList(fromIndex, entry.messages.size()));
        }
    }

    public void addUserMessage(String conversationId, String message) {
        add(conversationId, new ChatMessage("user", message));
    }

    public void addAssistantMessage(String conversationId, String message) {
        add(conversationId, new ChatMessage("assistant", message));
    }

    public void remove(String conversationId) {
        conversations.remove(conversationId);
    }

    /**
     * 清理指定用户和空间前缀下的全部短期对话记忆。
     *
     * @param conversationPrefix 会话作用域前缀
     */
    public void removeByPrefix(String conversationPrefix) {
        conversations.keySet().removeIf(key -> key.startsWith(conversationPrefix));
    }

    private void add(String conversationId, ChatMessage message) {
        long now = nanoClock.getAsLong();
        // 写入与容量淘汰共用一把锁，保证严格不超过 maxEntries；读取仍可并发。
        synchronized (conversations) {
            conversations.entrySet().removeIf(entry -> isExpired(entry.getValue(), now));
            Entry entry = conversations.computeIfAbsent(conversationId, ignored -> new Entry(now));
            entry.touch(now);
            synchronized (entry.messages) {
                entry.messages.add(message);
            }
            while (conversations.size() > maxEntries) {
                conversations.entrySet().stream()
                        .min(Comparator.comparingLong(candidate -> candidate.getValue().lastAccessNanos))
                        .ifPresent(oldest -> conversations.remove(oldest.getKey(), oldest.getValue()));
            }
        }
    }

    private Entry liveEntry(String conversationId) {
        long now = nanoClock.getAsLong();
        // computeIfPresent 原子完成「过期删除 / 访问续期」，避免并发下误删刚续期的条目。
        return conversations.computeIfPresent(conversationId, (ignored, entry) -> {
            if (isExpired(entry, now)) {
                return null;
            }
            entry.touch(now);
            return entry;
        });
    }

    private boolean isExpired(Entry entry, long now) {
        return now - entry.lastAccessNanos >= ttl.toNanos();
    }

    private static final class Entry {
        private final List<ChatMessage> messages = new ArrayList<>();
        private volatile long lastAccessNanos;

        private Entry(long lastAccessNanos) {
            this.lastAccessNanos = lastAccessNanos;
        }

        private void touch(long now) {
            lastAccessNanos = now;
        }
    }
}
