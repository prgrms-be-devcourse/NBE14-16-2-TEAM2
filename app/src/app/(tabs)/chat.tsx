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

import type { ActiveTask, Conversation } from '@/api/messages';
import {
  findHeldTasks,
  isBrowserFirst,
  toWork,
  type ViewChoice,
  type Work,
} from '@/browser/command-permission';
import { findHandoffUrl, findLeftUrl, isPageOf } from '@/browser/open-page';
import { useCommandLoop } from '@/browser/use-command-loop';
import { usePageCommands } from '@/browser/use-page-commands';
import { canAnswer, findWaitingCard } from '@/chat/can-answer';
import { canDecide } from '@/chat/can-decide';
import type { Message } from '@/chat/messages';
import { toAnswerKey, toPlanKey } from '@/chat/plan-locks';
import type { StopStates } from '@/chat/task-stops';
import { useChat } from '@/chat/use-chat';
import { useChatActions } from '@/chat/use-chat-actions';
import { useTaskResume } from '@/chat/use-task-resume';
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
  const {
    error: actionError,
    reflectedText,
    clearError,
    lockedCards,
    send,
    decide,
    answer,
    stop,
    stopStates,
    stops,
  } = useChatActions(conversation, refresh);
  const { resumeStates, resume } = useTaskResume(conversation, refresh, stops);
  const messages = conversation?.messages ?? [];
  const activeTasks = conversation?.activeTasks ?? [];

  const commands = usePageCommands();
  const status = useCommandLoop(commands.executeCommand, activeTasks, commands.closePage, stops);

  // 일이 시작되면 저절로 브라우저를 보여 주고, 사용자가 화면을 바꾸면 그 일이 끝날 때까지 그대로 둠
  const { pages } = commands;
  const openTaskId = pages.current?.taskId ?? null;
  const { work, handoffOrigin } = useMemo(
    () => toView(conversation, lockedCards, openTaskId, stopStates),
    [conversation, lockedCards, openTaskId, stopStates],
  );
  const isHandoff = handoffOrigin !== null;
  const workKey = work?.key ?? null;
  const [viewChoice, setViewChoice] = useState<ViewChoice | null>(null);
  const hasBrowser = work !== null && isPageOf(pages, work.taskId);
  const isBrowserShown = hasBrowser && isBrowserFirst(work, viewChoice);
  // 직접 하기 카드를 기다리며 브라우저를 볼 때만 페이지를 만질 수 있음
  const isUserControl = isHandoff && isBrowserShown;
  // 직접 하기 카드의 페이지를 다른 작업이 바꿨거나, 앱을 껐다 켜서 닫혔으면 다시 열 주소
  const handoffUrl =
    handoffOrigin !== null && work !== null
      ? findHandoffUrl(pages, work.taskId, handoffOrigin)
      : null;
  const isPageTaken = work !== null && findLeftUrl(pages, work.taskId) !== null;

  // 앱이 응답하지 않아 멈춘 작업. 앱을 열 때 저절로 이어서 하고, 그래도 멈춰 있으면 버튼을 누름
  // 사용자가 멈췄는데 다른 작업에 가려진 작업도 함께 보여 줌. 하나씩 이어서 하거나 멈출 수 있음
  const heldTasks = findHeldTasks(activeTasks, work, (taskId) => stopStates.has(taskId));

  function toHeldNotice({ taskId, status: taskStatus }: ActiveTask) {
    const stopState = stopStates.get(taskId);
    const resumeState = resumeStates.get(taskId);
    if (stopState === 'stopping' || (stopState === 'failed' && taskStatus !== 'AWAITING_APP')) {
      return STOP_NOTICE[stopState];
    }
    if (resumeState === undefined) {
      return stopState === 'failed' ? STOP_NOTICE.failed : '앱이 응답하지 않아 멈춘 작업이 있어요.';
    }
    return resumeState.error ?? '멈춘 작업을 이어서 하는 중이에요.';
  }

  // 취소를 요청하는 중이거나 이미 이어서 하는 중이면 누를 수 없음
  function canResume({ taskId, status: taskStatus }: ActiveTask) {
    return (
      taskStatus === 'AWAITING_APP' &&
      stopStates.get(taskId) !== 'stopping' &&
      resumeStates.get(taskId)?.error !== null
    );
  }

  function handleResume(taskId: number) {
    stops.release(taskId);
    resume(taskId);
  }

  // 취소를 요청하는 중에는 다시 누를 수 없음
  function toStopAction(taskId: number) {
    const state = stopStates.get(taskId);
    return state === 'stopping'
      ? null
      : { label: state === 'failed' ? '다시 멈추기' : '멈춤', onPress: () => stop(taskId) };
  }

  function toWorkNotice({ taskId, isChecking }: Work) {
    if (isHandoff) {
      return HANDOFF_NOTICE[isBrowserShown ? 'browser' : 'chat'];
    }
    if (stops.isStopped(taskId, activeTasks)) {
      return STOP_NOTICE[stopStates.get(taskId) ?? 'stopping'];
    }
    return isChecking ? '사이트에 반영됐는지 확인하는 중이에요.' : status;
  }

  function handleReopen(target: Work, url: string) {
    if (commands.reopenPage(target.taskId, url)) {
      setViewChoice({ workKey: target.key, isBrowser: true });
    }
  }

  // 질문을 기다리면 입력칸의 글은 그 질문의 답. 질문을 남겨 두고 새 요청을 보낼 수도 있음
  const question = findWaitingCard('QUESTION', messages, activeTasks);
  const [skippedQuestionId, setSkippedQuestionId] = useState<number | null>(null);
  const isReplying = question !== null && question.id !== skippedQuestionId;

  function handleSend(text: string) {
    return isReplying ? answer(question.taskId, question.id, { text }) : send(text);
  }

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

  // 위에 겹쳐 놓은 안내 줄의 높이. 대화와 브라우저를 이만큼 내려서 시작함
  // 안내 줄 아래에 놓고 키보드 높이를 계산하면 안내 줄만큼 모자라 입력칸이 가려짐
  // 화면 전체를 기준으로 계산하면 키보드가 열린 채 안내 줄이 바뀌어도 맞음
  const headerHeight = useHeaderHeight();
  const [noticeHeight, setNoticeHeight] = useState(0);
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
    if (message.type === 'PLAN') {
      const isLocked = lockedCards.has(toPlanKey(message.taskId, message.payload.planVersion));
      return !isLocked && canDecide(message, activeTasks);
    }
    return !lockedCards.has(toAnswerKey(message.id)) && canAnswer(message, activeTasks);
  }

  // 브라우저가 앞에 있으면 위에, 대화에서는 누른 버튼과 가까운 입력칸 바로 위에 표시
  const errorNotices = (
    <>
      {error !== null && <NoticeBar text={error} action="다시 시도" onPress={() => refresh()} />}
      {actionError !== null && <NoticeBar text={actionError} action="닫기" onPress={clearError} />}
    </>
  );

  return (
    <ThemedView style={styles.container}>
      <View
        onLayout={(event) => setNoticeHeight(event.nativeEvent.layout.height)}
        style={styles.notices}>
        {work !== null && (hasBrowser || !isHandoff) && (
          <NoticeBar
            text={toWorkNotice(work)}
            action={hasBrowser ? (isBrowserShown ? '대화 보기' : '브라우저 보기') : null}
            onPress={() => setViewChoice({ workKey: work.key, isBrowser: !isBrowserShown })}
            secondAction={work.canStop ? toStopAction(work.taskId) : null}
          />
        )}
        {work !== null && handoffUrl !== null && (
          <NoticeBar
            text={
              isPageTaken
                ? '다른 작업이 페이지를 바꿨어요. 다시 열어서 직접 해 주세요.'
                : '직접 할 페이지가 닫혀 있어요. 열어서 직접 해 주세요.'
            }
            action={isPageTaken ? '다시 열기' : '열기'}
            onPress={() => handleReopen(work, handoffUrl)}
          />
        )}
        {heldTasks.map((task) => (
          <NoticeBar
            key={task.taskId}
            text={toHeldNotice(task)}
            action={canResume(task) ? '이어서 하기' : null}
            onPress={() => handleResume(task.taskId)}
            secondAction={toStopAction(task.taskId)}
          />
        ))}
        {hiddenNotice !== null && (
          <NoticeBar text={hiddenNotice} action={null} onPress={() => undefined} />
        )}
        {isBrowserShown && errorNotices}
      </View>

      <View style={styles.container}>
        {/* 대화를 보는 동안에도 닫지 않고 뒤에 둠. 닫으면 승인한 뒤 이어서 입력할 화면이 사라짐 */}
        {/* 직접 할 때만 키보드에 맞춰 줄임. 평소에 줄이면 조작 중인 페이지의 모양이 바뀜 */}
        <KeyboardAvoidingView
          behavior="padding"
          enabled={isUserControl}
          keyboardVerticalOffset={headerHeight}
          style={[StyleSheet.absoluteFill, { paddingTop: noticeHeight }]}>
          <BrowserView commands={commands} isUserControl={isUserControl} />
        </KeyboardAvoidingView>

        {/* display: none으로 숨기면 그동안 온 카드의 높이를 몰라 끝까지 스크롤하지 못하므로 투명하게만 함 */}
        <ThemedView
          pointerEvents={isBrowserShown ? 'none' : 'auto'}
          accessibilityElementsHidden={isBrowserShown}
          importantForAccessibility={isBrowserShown ? 'no-hide-descendants' : 'auto'}
          style={[StyleSheet.absoluteFill, isBrowserShown && styles.hidden]}>
          <KeyboardAvoidingView
            behavior="padding"
            keyboardVerticalOffset={headerHeight}
            style={[styles.container, { paddingTop: noticeHeight }]}>
            <FlatList
              ref={listRef}
              data={messages}
              keyExtractor={(message) => String(message.id)}
              renderItem={({ item }) => (
                <MessageItem
                  message={item}
                  isWaiting={isWaiting(item)}
                  onDecide={(decision, planVersion) => decide(item.taskId, decision, planVersion)}
                  onAnswer={(optionId) => answer(item.taskId, item.id, { optionId })}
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
            {question !== null && (
              <NoticeBar
                text={isReplying ? `답장: ${question.content}` : '답을 기다리는 질문이 있어요.'}
                action={isReplying ? '새 요청 쓰기' : '질문에 답하기'}
                onPress={() => setSkippedQuestionId(isReplying ? question.id : null)}
              />
            )}
            <ChatInput
              placeholder={isReplying ? '답을 입력하세요' : '메시지를 입력하세요'}
              sendLabel={isReplying ? '답 보내기' : '보내기'}
              reflectedText={reflectedText}
              onSend={handleSend}
            />
          </KeyboardAvoidingView>
        </ThemedView>
      </View>
    </ThemedView>
  );
}

const HANDOFF_NOTICE = {
  chat: '직접 할 일이 있어요.',
  browser: '직접 할 일을 마치면 대화로 돌아가 계속을 눌러 주세요.',
};

const STOP_NOTICE = {
  stopping: '작업을 멈추는 중이에요.',
  failed: '서버에서 작업을 취소하지 못했어요. 앱은 이 작업을 더 진행하지 않아요.',
};

// 화면에 보여 줄 일. 앱이 진행 중인 작업이 없고 직접 하기 카드를 기다리면 그 카드의 일을 보여 줌
// 진행 중인 작업이 있으면 같은 브라우저를 쓰므로 사용자가 만질 수 없음. 계속을 누른 카드도 바로 막음
// handoffOrigin: 직접 할 사이트. 직접 할 일이 없으면 null
function toView(
  conversation: Conversation | null,
  lockedCards: ReadonlySet<string>,
  openTaskId: number | null,
  stopStates: StopStates,
): { work: Work | null; handoffOrigin: string | null } {
  const { messages = [], activeTasks = [] } = conversation ?? {};
  const work = toWork(activeTasks, openTaskId, (taskId) => stopStates.has(taskId));
  const card = findWaitingCard('HANDOFF', messages, activeTasks);
  if ((work !== null && !work.isWaitingForUser) || !card || lockedCards.has(toAnswerKey(card.id))) {
    return { work, handoffOrigin: null };
  }
  return {
    work: {
      key: `handoff:${card.id}`,
      taskId: card.taskId,
      isWaitingForUser: true,
      isChecking: false,
      canStop: false,
    },
    handoffOrigin: card.payload.siteOrigin,
  };
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
  notices: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    zIndex: 1,
  },
  hidden: {
    opacity: 0,
  },
  messages: {
    gap: Spacing.three,
    padding: Spacing.three,
  },
});
