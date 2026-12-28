import { useHeaderHeight } from 'expo-router/react-navigation';
import { useEffect, useRef, useState } from 'react';
import {
  BackHandler,
  FlatList,
  KeyboardAvoidingView,
  StyleSheet,
  View,
} from 'react-native';

import { toWorkKey } from '@/browser/command-permission';
import { useCommandLoop } from '@/browser/use-command-loop';
import { usePageCommands } from '@/browser/use-page-commands';
import { canDecide } from '@/chat/can-decide';
import type { Message } from '@/chat/messages';
import { useChat } from '@/chat/use-chat';
import { useChatActions } from '@/chat/use-chat-actions';
import { BrowserView } from '@/components/browser-view';
import { ChatInput } from '@/components/chat-input';
import { MessageItem } from '@/components/message-item';
import { NoticeBar } from '@/components/notice-bar';
import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';

// 채팅 화면. 앱이 페이지를 조작하는 동안에는 대화 대신 브라우저를 보여 줌
export default function ChatScreen() {
  const { conversation, error, refresh } = useChat();
  const { error: actionError, clearError, decided, send, decide } = useChatActions(refresh);
  const activeTasks = conversation?.activeTasks ?? [];

  const commands = usePageCommands();
  const status = useCommandLoop(commands.executeCommand, activeTasks, commands.closePage);

  // 일이 시작되면 저절로 브라우저를 보여 주고, 사용자가 대화로 돌아오면 그 일이 끝날 때까지 다시 바꾸지 않음
  const workKey = toWorkKey(activeTasks);
  const [closedWorkKey, setClosedWorkKey] = useState<string | null>(null);
  const hasBrowser = workKey !== null && commands.page !== null;
  const isBrowserShown = hasBrowser && closedWorkKey !== workKey;

  // 뒤로 가기로 앱을 나가면 조작이 멈추므로, 브라우저가 보일 때는 대화로 돌아감
  useEffect(() => {
    if (!isBrowserShown) {
      return;
    }
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      setClosedWorkKey(workKey);
      return true;
    });
    return () => subscription.remove();
  }, [isBrowserShown, workKey]);

  const headerHeight = useHeaderHeight();
  const listRef = useRef<FlatList<Message>>(null);

  function scrollToLatest() {
    listRef.current?.scrollToEnd({ animated: true });
  }

  // 누른 카드는 서버의 답이 대화에 나올 때까지 다시 누를 수 없음
  function isWaiting(message: Message) {
    const isDecided =
      message.type === 'PLAN' &&
      decided?.taskId === message.taskId &&
      decided.planVersion === message.payload.planVersion;
    return !isDecided && canDecide(message, activeTasks);
  }

  return (
    <ThemedView style={styles.container}>
      {workKey !== null && (
        <NoticeBar
          text={status}
          action={hasBrowser ? (isBrowserShown ? '대화 보기' : '브라우저 보기') : null}
          onPress={() => setClosedWorkKey(isBrowserShown ? workKey : null)}
        />
      )}

      <View style={styles.container}>
        {/* 대화를 보는 동안에도 닫지 않고 뒤에 둠. 닫으면 승인한 뒤 이어서 입력할 화면이 사라짐 */}
        <View
          style={StyleSheet.absoluteFill}
          accessibilityElementsHidden={!isBrowserShown}
          importantForAccessibility={isBrowserShown ? 'auto' : 'no-hide-descendants'}>
          <BrowserView commands={commands} />
        </View>

        <ThemedView style={[StyleSheet.absoluteFill, isBrowserShown && styles.hidden]}>
          <KeyboardAvoidingView
            behavior="padding"
            keyboardVerticalOffset={headerHeight}
            style={styles.container}>
            <FlatList
              ref={listRef}
              data={conversation?.messages ?? []}
              keyExtractor={(message) => String(message.id)}
              renderItem={({ item }) => (
                <MessageItem
                  message={item}
                  isWaiting={isWaiting(item)}
                  onDecide={(decision, planVersion) => decide(item.taskId, decision, planVersion)}
                />
              )}
              ListEmptyComponent={
                error === null ? (
                  <ThemedText themeColor="textSecondary">
                    {conversation === null ? '대화를 불러오는 중이에요.' : '아직 대화가 없어요.'}
                  </ThemedText>
                ) : undefined
              }
              onContentSizeChange={scrollToLatest}
              onLayout={scrollToLatest}
              keyboardShouldPersistTaps="handled"
              style={styles.container}
              contentContainerStyle={styles.messages}
            />
            {error !== null && <NoticeBar text={error} action="다시 시도" onPress={refresh} />}
            {actionError !== null && (
              <NoticeBar text={actionError} action="닫기" onPress={clearError} />
            )}
            <ChatInput onSend={send} />
          </KeyboardAvoidingView>
        </ThemedView>
      </View>
    </ThemedView>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
  hidden: {
    display: 'none',
  },
  messages: {
    gap: Spacing.three,
    padding: Spacing.three,
  },
});
