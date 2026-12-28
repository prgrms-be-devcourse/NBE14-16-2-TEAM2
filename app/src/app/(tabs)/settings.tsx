import { router } from 'expo-router';
import { useState } from 'react';
import { Pressable, StyleSheet } from 'react-native';

import { ApiError } from '@/api/client';
import { getHealth } from '@/api/health';
import { ScreenPlaceholder } from '@/components/screen-placeholder';
import { ThemedText } from '@/components/themed-text';
import { Spacing } from '@/constants/theme';
import { getDeviceId } from '@/device/device-store';
import { useTheme } from '@/hooks/use-theme';

type CheckState =
  | { type: 'idle' }
  | { type: 'loading' }
  | { type: 'success' }
  | { type: 'failure'; message: string; code: string };

export default function SettingsScreen() {
  const theme = useTheme();
  const [check, setCheck] = useState<CheckState>({ type: 'idle' });
  const isLoading = check.type === 'loading';

  async function checkServer() {
    setCheck({ type: 'loading' });
    try {
      await getHealth();
      setCheck({ type: 'success' });
    } catch (error) {
      setCheck(
        error instanceof ApiError
          ? { type: 'failure', message: error.message, code: error.code }
          : { type: 'failure', message: '알 수 없는 오류가 발생했어요.', code: 'UNKNOWN' },
      );
    }
  }

  return (
    <ScreenPlaceholder title="설정">
      {/* 개발용 연결 확인. 실제 설정 화면을 만들 때 삭제 */}
      <Pressable
        accessibilityRole="button"
        disabled={isLoading}
        onPress={checkServer}
        style={[styles.button, { backgroundColor: theme.backgroundSelected }]}>
        <ThemedText>{isLoading ? '확인하는 중...' : '서버 연결 확인'}</ThemedText>
      </Pressable>

      {check.type === 'success' && (
        <ThemedText style={styles.result}>
          ✅ 서버에 연결됐어요.
          {'\n'}
          기기 번호: {getDeviceId() ?? '없음'}
        </ThemedText>
      )}
      {check.type === 'failure' && (
        <ThemedText style={styles.result}>
          ❌ {check.message}
          {'\n'}
          {check.code}
        </ThemedText>
      )}

      {/* 개발용 브라우저 화면 열기. 채팅에서 브라우저를 열게 되면 삭제 */}
      <Pressable
        accessibilityRole="button"
        onPress={() => router.push('/browser')}
        style={[styles.button, { backgroundColor: theme.backgroundSelected }]}>
        <ThemedText>브라우저 열기</ThemedText>
      </Pressable>
    </ScreenPlaceholder>
  );
}

const styles = StyleSheet.create({
  button: {
    paddingHorizontal: Spacing.four,
    paddingVertical: Spacing.three,
    borderRadius: Spacing.two,
  },
  result: {
    textAlign: 'center',
  },
});
