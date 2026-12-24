import { useHeaderHeight } from 'expo-router/react-navigation';
import { useRef } from 'react';
import { FlatList, KeyboardAvoidingView, StyleSheet } from 'react-native';

import type { Message } from '@/chat/messages';
import { useSampleChat } from '@/chat/use-sample-chat';
import { ChatInput } from '@/components/chat-input';
import { MessageItem } from '@/components/message-item';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';

// 채팅 화면. 오래된 메시지부터 차례로 표시
export default function ChatScreen() {
  const { messages, activePlan, send, decide } = useSampleChat();
  const headerHeight = useHeaderHeight();
  const listRef = useRef<FlatList<Message>>(null);

  function scrollToLatest() {
    listRef.current?.scrollToEnd({ animated: true });
  }

  // 지금 승인을 기다리는 제안의 카드만 누를 수 있음. 지난 카드의 버튼은 꺼짐
  function isWaiting(message: Message) {
    return (
      message.type === 'PLAN' &&
      message.taskId === activePlan?.taskId &&
      message.payload.planVersion === activePlan.planVersion
    );
  }

  return (
    <ThemedView style={styles.container}>
      <KeyboardAvoidingView
        behavior="padding"
        keyboardVerticalOffset={headerHeight}
        style={styles.container}>
        <FlatList
          ref={listRef}
          data={messages}
          keyExtractor={(message) => String(message.id)}
          renderItem={({ item }) => (
            <MessageItem
              message={item}
              isWaiting={isWaiting(item)}
              onDecide={(decision, planVersion) => decide(item.taskId, decision, planVersion)}
            />
          )}
          onContentSizeChange={scrollToLatest}
          onLayout={scrollToLatest}
          keyboardShouldPersistTaps="handled"
          style={styles.container}
          contentContainerStyle={styles.messages}
        />
        <ChatInput onSend={send} />
      </KeyboardAvoidingView>
    </ThemedView>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
  messages: {
    gap: Spacing.three,
    padding: Spacing.three,
  },
});
