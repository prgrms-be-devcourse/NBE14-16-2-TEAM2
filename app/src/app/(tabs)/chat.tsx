import { useFocusEffect } from 'expo-router';
import { useHeaderHeight } from 'expo-router/react-navigation';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  BackHandler,
  FlatList,
  Keyboard,
  KeyboardAvoidingView,
  StyleSheet,
  View,
} from 'react-native';

import { isBrowserFirst, toWork, type ViewChoice } from '@/browser/command-permission';
import { useCommandLoop } from '@/browser/use-command-loop';
import { usePageCommands } from '@/browser/use-page-commands';
import { canDecide } from '@/chat/can-decide';
import type { Message } from '@/chat/messages';
import { toPlanKey } from '@/chat/plan-locks';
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
  const { error: actionError, clearError, lockedPlans, send, decide } = useChatActions(refresh);
  const activeTasks = conversation?.activeTasks ?? [];

  const commands = usePageCommands();
  const status = useCommandLoop(commands.executeCommand, activeTasks, commands.closePage);

  // 일이 시작되면 저절로 브라우저를 보여 주고, 사용자가 화면을 바꾸면 그 일이 끝날 때까지 그대로 둠
  const work = useMemo(() => toWork(conversation?.activeTasks ?? []), [conversation]);
  const workKey = work?.key ?? null;
  const [viewChoice, setViewChoice] = useState<ViewChoice | null>(null);
  const hasBrowser = work !== null && commands.page !== null;
  const isBrowserShown = hasBrowser && isBrowserFirst(work, viewChoice);

  // 브라우저에 가려진 서버의 안내. 반영됐는지 확인하지 못했다는 안내도 대화의 메시지로 옴
  const latest = conversation?.messages.at(-1);
  const hiddenNotice =
    isBrowserShown && latest?.role === 'AGENT' && latest.type === 'TEXT' ? latest.content : null;

  // 뒤로 가기로 앱을 나가면 조작이 멈추므로, 브라우저가 보일 때는 대화로 돌아감
  // 다른 탭에 있을 때는 뒤로 가기를 가로채지 않음
  useFocusEffect(
    useCallback(() => {
      if (!isBrowserShown || workKey === null) {
        return;
      }
      const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
        setViewChoice({ workKey, isBrowser: false });
        return true;
      });
      return () => subscription.remove();
    }, [isBrowserShown, workKey]),
  );

  const headerHeight = useHeaderHeight();
  const listRef = useRef<FlatList<Message>>(null);

  // FlatList의 scrollToEnd는 아직 그리지 않은 카드의 높이를 어림해 끝까지 가지 못함. 실제 내용의 끝으로 이동
  // 새 카드가 화면에 그려지기 전에 부르면 그 전의 끝까지만 가므로, 다음 프레임에 이동
  const scrollToLatest = useCallback(() => {
    requestAnimationFrame(() => {
      listRef.current?.getScrollResponder()?.scrollToEnd({ animated: false });
    });
  }, []);

  useEffect(() => {
    if (isBrowserShown) {
      Keyboard.dismiss();
    } else {
      scrollToLatest(); // 대화로 돌아오면 새 카드부터 보여 줌
    }
  }, [isBrowserShown, scrollToLatest]);

  // 누른 카드는 최신 대화를 받을 때까지 다시 누를 수 없음
  function isWaiting(message: Message) {
    const isLocked =
      message.type === 'PLAN' &&
      lockedPlans.has(toPlanKey(message.taskId, message.payload.planVersion));
    return !isLocked && canDecide(message, activeTasks);
  }

  // 브라우저가 앞에 있으면 위에, 대화에서는 입력칸 바로 위에 표시. 대화에서도 위에 두면 키보드가 입력칸을 가림
  const errorNotices = (
    <>
      {error !== null && <NoticeBar text={error} action="다시 시도" onPress={() => refresh()} />}
      {actionError !== null && <NoticeBar text={actionError} action="닫기" onPress={clearError} />}
    </>
  );

  return (
    <ThemedView style={styles.container}>
      {workKey !== null && (
        <NoticeBar
          text={status}
          action={hasBrowser ? (isBrowserShown ? '대화 보기' : '브라우저 보기') : null}
          onPress={() => setViewChoice({ workKey, isBrowser: !isBrowserShown })}
        />
      )}
      {hiddenNotice !== null && (
        <NoticeBar text={hiddenNotice} action={null} onPress={() => undefined} />
      )}
      {isBrowserShown && errorNotices}

      <View style={styles.container}>
        {/* 대화를 보는 동안에도 닫지 않고 뒤에 둠. 닫으면 승인한 뒤 이어서 입력할 화면이 사라짐 */}
        <View style={StyleSheet.absoluteFill}>
          <BrowserView commands={commands} />
        </View>

        {/* display: none으로 숨기면 그동안 온 카드의 높이를 몰라 끝까지 스크롤하지 못하므로 투명하게만 함 */}
        <ThemedView
          pointerEvents={isBrowserShown ? 'none' : 'auto'}
          accessibilityElementsHidden={isBrowserShown}
          importantForAccessibility={isBrowserShown ? 'no-hide-descendants' : 'auto'}
          style={[StyleSheet.absoluteFill, isBrowserShown && styles.hidden]}>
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
            {!isBrowserShown && errorNotices}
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
    opacity: 0,
  },
  messages: {
    gap: Spacing.three,
    padding: Spacing.three,
  },
});
