package com.example.workbench.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ConversationMemoryTest {

    @Test
    void returnsOnlyTheMostRecentCompleteRounds() {
        ConversationMemory memory = new ConversationMemory();
        for (int round = 1; round <= 6; round++) {
            memory.addUserMessage("conversation-1", "问题 " + round);
            memory.addAssistantMessage("conversation-1", "回答 " + round);
        }

        assertThat(memory.recent("conversation-1", 4))
                .extracting(ChatMessage::content)
                .containsExactly("问题 3", "回答 3", "问题 4", "回答 4", "问题 5", "回答 5", "问题 6", "回答 6");
    }

    @Test
    void expiresIdleConversationAfterTtl() {
        AtomicLong clock = new AtomicLong(0);
        ConversationMemory memory = new ConversationMemory(Duration.ofSeconds(60), 10, clock::get);
        memory.addUserMessage("conversation-1", "问题");

        clock.set(Duration.ofSeconds(61).toNanos());

        assertThat(memory.get("conversation-1")).isEmpty();
        assertThat(memory.recent("conversation-1", 1)).isEmpty();
    }

    @Test
    void readingRefreshesTtl() {
        AtomicLong clock = new AtomicLong(0);
        ConversationMemory memory = new ConversationMemory(Duration.ofSeconds(60), 10, clock::get);
        memory.addUserMessage("conversation-1", "问题");

        clock.set(Duration.ofSeconds(50).toNanos());
        assertThat(memory.get("conversation-1")).hasSize(1);
        clock.set(Duration.ofSeconds(100).toNanos());

        assertThat(memory.get("conversation-1")).hasSize(1);
    }

    @Test
    void evictsLeastRecentlyUsedWhenCapacityExceeded() {
        AtomicLong clock = new AtomicLong(0);
        ConversationMemory memory = new ConversationMemory(Duration.ofHours(1), 2, clock::get);
        memory.addUserMessage("conversation-1", "first");
        clock.incrementAndGet();
        memory.addUserMessage("conversation-2", "second");
        clock.incrementAndGet();
        // 访问 conversation-1，使它比 conversation-2 更新。
        memory.get("conversation-1");
        clock.incrementAndGet();
        memory.addUserMessage("conversation-3", "third");

        assertThat(memory.get("conversation-1")).hasSize(1);
        assertThat(memory.get("conversation-2")).isEmpty();
        assertThat(memory.get("conversation-3")).hasSize(1);
    }

    @Test
    void removeByPrefixStillRemovesAllMatchingConversations() {
        ConversationMemory memory = new ConversationMemory();
        memory.addUserMessage("user-1:conversation-1", "a");
        memory.addUserMessage("user-1:conversation-2", "b");
        memory.addUserMessage("user-2:conversation-1", "c");

        memory.removeByPrefix("user-1:");

        assertThat(memory.get("user-1:conversation-1")).isEmpty();
        assertThat(memory.get("user-1:conversation-2")).isEmpty();
        assertThat(memory.get("user-2:conversation-1")).hasSize(1);
    }

    @Test
    void rejectsNonPositiveBounds() {
        assertThatThrownBy(() -> new ConversationMemory(Duration.ZERO, 10, System::nanoTime))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConversationMemory(Duration.ofHours(1), 0, System::nanoTime))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
