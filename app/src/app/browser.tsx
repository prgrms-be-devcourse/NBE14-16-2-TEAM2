import { Stack } from 'expo-router';
import { useRef, useState } from 'react';
import { Pressable, ScrollView, StyleSheet } from 'react-native';
import { WebView } from 'react-native-webview';

import type { ExecutionResult } from '@/browser/check-command';
import type { Command, PageCommand } from '@/browser/page-script';
import { createCheckCases, createTestCommand, createTestPermission } from '@/browser/test-command';
import { usePageCommands } from '@/browser/use-page-commands';
import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';
import { useTheme } from '@/hooks/use-theme';

// 서버 없이 시험할 때 연습용 신청서에 넣을 값. HEDGEV2-29에서 서버의 명령을 받게 되면 삭제
// 마케팅 수신 동의는 미리 골라져 있으므로 원하지 않는다고 명시
const FORM_VALUES: NonNullable<Command['expectedValues']> = [
  { elementNo: 1, label: '이름', value: '김햇지' },
  { elementNo: 2, label: '이메일', value: 'hedge@example.com' },
  { elementNo: 3, label: '참가 분야', value: '백엔드' },
  { elementNo: 4, label: '참가 방식', value: '온라인' },
  { elementNo: 5, label: '신청 이유', value: '앱에서 자동으로 입력한 연습용 신청' },
  { elementNo: 6, label: '개인정보 수집 동의', value: '선택함' },
  { elementNo: 7, label: '마케팅 수신 동의', value: '선택 안 함' },
];

// 앱 안의 브라우저 화면. 웹페이지를 열고, 명령을 보내 페이지를 글로 읽음
export default function BrowserScreen() {
  const pageUrl = process.env.EXPO_PUBLIC_PRACTICE_URL;
  const theme = useTheme();
  const {
    webViewRef,
    handleMessage,
    handleLoadStart,
    handleLoadEnd,
    handleLoadError,
    executeCommand,
  } = usePageCommands();
  const [isBusy, setIsBusy] = useState(false);
  const hasClickedRef = useRef(false); // 신청하기를 눌렀는지. 두 번 신청하지 않도록 기억
  const [message, setMessage] = useState('버튼을 누르면 화면을 읽어요.');
  const [screenText, setScreenText] = useState<string | null>(null);

  function execute(url: string, command: PageCommand) {
    return executeCommand(command, createTestPermission(url));
  }

  // 가짜 명령으로 실행 전 확인을 시험하고, 예상한 결과와 같은지 표시
  async function testChecks() {
    if (!pageUrl) {
      return;
    }
    setIsBusy(true);
    setMessage('실행 전 확인을 시험하는 중...');
    try {
      const lines: string[] = [];
      for (const { name, command, expected } of createCheckCases(pageUrl)) {
        const result = await execute(pageUrl, command);
        const actual = result.errorCode ?? result.status;
        lines.push(
          actual === expected ? `✅ ${name}: ${actual}` : `❌ ${name}: ${actual} (예상: ${expected})`,
        );
      }
      setMessage(lines.join('\n'));
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '알 수 없는 오류가 발생했어요.');
    } finally {
      setIsBusy(false);
    }
  }

  async function readScreen() {
    if (!pageUrl) {
      return;
    }
    setMessage('읽는 중...');
    try {
      const command = createTestCommand(pageUrl, { type: 'READ' });
      const result = await execute(pageUrl, command);
      setMessage(result.errorCode ?? result.status); // 성공은 'DONE', 실패는 실패 코드
      setScreenText(result.screen?.text ?? null); // 글이 있으면 저장, 없으면 null
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '알 수 없는 오류가 발생했어요.');
    }
  }

  // 읽기 → 입력 → 신청하기 한 번 누르기 → 새 페이지 다시 읽기
  async function fillAndSubmit() {
    if (!pageUrl) {
      return;
    }
    if (hasClickedRef.current) {
      setMessage('이미 신청하기를 눌렀어요. 다시 시험하려면 뒤로 갔다가 브라우저를 새로 열어 주세요.');
      return;
    }

    setIsBusy(true);
    setMessage('신청서를 읽는 중...');
    try {
      const readCommand = createTestCommand(pageUrl, { type: 'READ' });
      let screen = getScreen(await execute(pageUrl, readCommand));
      let screenCommandId = readCommand.commandId; // 마지막으로 읽은 화면의 번호

      for (const field of FORM_VALUES) {
        setMessage(`${field.label} 입력하는 중...`);

        const command = createTestCommand(pageUrl, {
          type: 'INPUT',
          elementNo: field.elementNo,
          label: field.label,
          value: field.value,
          screenCommandId,
        });
        const result = await execute(pageUrl, command);

        // 입력에 실패하면 getScreen에서 오류가 나므로 제출까지 가지 않음
        screen = getScreen(result);
        screenCommandId = command.commandId;
        setScreenText(screen.text);
      }

      // 제출 버튼이 하나일 때만 누름. 여러 개면 어느 것을 눌러야 하는지 알 수 없음
      if (screen.submissionTargets.length !== 1) {
        throw new Error('제출 버튼을 하나로 정할 수 없어서 멈췄어요.');
      }
      const [{ elementNo, ...expectedTarget }] = screen.submissionTargets;

      setMessage('신청하기를 누르고 새 페이지를 기다리는 중...');
      hasClickedRef.current = true;
      const submitted = await execute(
        pageUrl,
        createTestCommand(pageUrl, {
          type: 'CLICK',
          elementNo,
          screenCommandId,
          expectedValues: FORM_VALUES,
          expectedTarget,
        }),
      );

      setScreenText(submitted.screen?.text ?? null);
      if (submitted.status === 'DONE') {
        setMessage('신청하기를 눌렀어요. 아래 글에서 신청됐는지 확인해 주세요.');
      } else if (submitted.errorCode === 'RESULT_UNKNOWN') {
        setMessage('신청됐는지 알 수 없어요. 다시 누르지 말고 신청 내역을 확인해 주세요. (RESULT_UNKNOWN)');
      } else {
        hasClickedRef.current = false; // 누르기 전에 멈춘 경우라 다시 시도 가능
        setMessage(`누르지 않고 멈췄어요. (${submitted.errorCode})`);
      }
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '알 수 없는 오류가 발생했어요.');
    } finally {
      setIsBusy(false);
    }
  }

  return (
    <ThemedView style={styles.container}>
      <Stack.Screen options={{ headerShown: true, title: '브라우저' }} />

      <ThemedView style={styles.info}>
        <ThemedText type="small">주소: {pageUrl ?? '없음. app/.env를 확인해 주세요.'}</ThemedText>
        <Pressable
          accessibilityRole="button"
          disabled={isBusy}
          onPress={readScreen}
          style={[styles.button, { backgroundColor: theme.backgroundSelected }]}>
          <ThemedText>화면 읽기</ThemedText>
        </Pressable>
        <Pressable
          accessibilityRole="button"
          disabled={isBusy}
          onPress={fillAndSubmit}
          style={[styles.button, { backgroundColor: theme.backgroundSelected }]}>
          <ThemedText>{isBusy ? '진행하는 중...' : '입력하고 제출하기'}</ThemedText>
        </Pressable>
        <Pressable
          accessibilityRole="button"
          disabled={isBusy}
          onPress={testChecks}
          style={[styles.button, { backgroundColor: theme.backgroundSelected }]}>
          <ThemedText>실행 전 확인 시험</ThemedText>
        </Pressable>
        <ThemedText type="small">{message}</ThemedText>
      </ThemedView>

      {screenText !== null && (
        <ScrollView style={styles.screenText} contentContainerStyle={styles.screenTextContent}>
          <ThemedText type="small">{screenText}</ThemedText>
        </ScrollView>
      )}

      {pageUrl && (
        <WebView
          ref={webViewRef}
          source={{ uri: pageUrl }}
          onMessage={handleMessage}
          onLoadStart={handleLoadStart}
          onLoadEnd={handleLoadEnd}
          onError={handleLoadError}
          setSupportMultipleWindows={false}
        />
      )}
    </ThemedView>
  );
}

// 성공한 결과에서 화면을 꺼냄. 실패했으면 오류를 내서 다음 단계로 가지 않게 함
function getScreen(result: ExecutionResult) {
  if (result.status === 'FAILED') {
    throw new Error(`화면을 다루지 못해서 멈췄어요. (${result.errorCode})`);
  }
  return result.screen;
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
  info: {
    gap: Spacing.two,
    padding: Spacing.three,
  },
  button: {
    alignItems: 'center',
    paddingVertical: Spacing.three,
    borderRadius: Spacing.two,
  },
  // 읽은 글이 길어도 웹페이지가 보이도록 높이를 제한
  screenText: {
    flexGrow: 0,
    maxHeight: '40%',
  },
  screenTextContent: {
    padding: Spacing.three,
  },
});
