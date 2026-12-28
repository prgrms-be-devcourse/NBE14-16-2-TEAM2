import { router } from 'expo-router';
import { useState } from 'react';
import { KeyboardAvoidingView, Pressable, ScrollView, StyleSheet, TextInput } from 'react-native';

import { logIn, signUp } from '@/api/auth';
import { ApiError } from '@/api/client';
import { saveToken } from '@/auth/token-store';
import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { MaxContentWidth, Spacing } from '@/constants/theme';
import { clearDeviceId } from '@/device/device-store';
import { useTheme } from '@/hooks/use-theme';

// 로그인과 회원가입을 한 화면에서 전환
export default function LoginScreen() {
  const theme = useTheme();
  const [isSignUp, setIsSignUp] = useState(false);
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [isBusy, setIsBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);

  const title = isSignUp ? '회원가입' : '로그인';
  const inputStyle = [styles.input, { color: theme.text, backgroundColor: theme.backgroundElement }];

  async function submit() {
    setIsBusy(true);
    setMessage(null);
    const trimmedEmail = email.trim(); // 자동 완성이 붙인 공백 제거
    try {
      if (isSignUp) {
        await signUp(trimmedEmail, password);
        setIsSignUp(false); // 이어서 하는 로그인이 실패해도 다시 가입하지 않게 함
      }
      const { accessToken } = await logIn(trimmedEmail, password);
      await clearDeviceId(); // 이전 계정의 기기 번호. 새 번호는 채팅 화면이 열리면 받음
      saveToken(accessToken);
      router.replace('/chat'); // 로그인 화면을 교체하므로 뒤로 가기로 돌아오지 않음
    } catch (error) {
      setMessage(toErrorMessage(error));
    } finally {
      setIsBusy(false);
    }
  }

  function switchMode() {
    setIsSignUp(!isSignUp);
    setMessage(null);
  }

  return (
    <ThemedView style={styles.container}>
      <KeyboardAvoidingView behavior="padding" style={styles.container}>
        <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.content}>
          <ThemedText type="subtitle">{title}</ThemedText>

          <TextInput
            accessibilityLabel="이메일"
            autoCapitalize="none"
            autoComplete="email"
            autoCorrect={false}
            editable={!isBusy}
            keyboardType="email-address"
            placeholder="이메일"
            placeholderTextColor={theme.textSecondary}
            value={email}
            onChangeText={setEmail}
            style={inputStyle}
          />
          <TextInput
            accessibilityLabel="비밀번호"
            autoCapitalize="none"
            autoComplete="password"
            autoCorrect={false}
            editable={!isBusy}
            placeholder="비밀번호"
            placeholderTextColor={theme.textSecondary}
            value={password}
            onChangeText={setPassword}
            style={inputStyle}
            secureTextEntry
          />

          {isSignUp && (
            <ThemedText type="small" themeColor="textSecondary">
              비밀번호는 공백 없이 영문, 숫자, 특수문자로 8자 이상 64자 이하
            </ThemedText>
          )}
          {message !== null && (
            <ThemedText accessibilityRole="alert" type="small">
              {message}
            </ThemedText>
          )}

          <Pressable
            accessibilityRole="button"
            disabled={isBusy}
            onPress={submit}
            style={[
              styles.button,
              { backgroundColor: theme.backgroundSelected },
              isBusy && styles.disabled,
            ]}>
            <ThemedText>{isBusy ? '잠시만 기다려 주세요...' : title}</ThemedText>
          </Pressable>
          <Pressable
            accessibilityRole="button"
            disabled={isBusy}
            onPress={switchMode}
            style={styles.button}>
            <ThemedText type="small">
              {isSignUp ? '이미 계정이 있어요. 로그인하기' : '계정이 없어요. 회원가입하기'}
            </ThemedText>
          </Pressable>
        </ScrollView>
      </KeyboardAvoidingView>
    </ThemedView>
  );
}

const FIELD_NAMES: Record<string, string> = { email: '이메일', password: '비밀번호' };

// 서버의 message를 보여 주고, 필드별 이유가 있으면 아래에 덧붙임
function toErrorMessage(error: unknown) {
  if (!(error instanceof ApiError)) {
    return '알 수 없는 오류가 발생했어요.';
  }
  const reasons = error.errors.map(({ field, reason }) => `${FIELD_NAMES[field] ?? field}: ${reason}`);
  return [error.message, ...reasons].join('\n');
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
  content: {
    flexGrow: 1,
    justifyContent: 'center',
    gap: Spacing.three,
    width: '100%',
    maxWidth: MaxContentWidth,
    alignSelf: 'center',
    padding: Spacing.four,
  },
  input: {
    paddingHorizontal: Spacing.three,
    paddingVertical: Spacing.three,
    borderRadius: Spacing.two,
    fontSize: 16,
  },
  button: {
    alignItems: 'center',
    paddingVertical: Spacing.three,
    borderRadius: Spacing.two,
  },
  disabled: {
    opacity: 0.5,
  },
});
