import { useRouter } from 'expo-router';
import { Pressable, StyleSheet } from 'react-native';

import { ScreenPlaceholder } from '@/components/screen-placeholder';
import { ThemedText } from '@/components/themed-text';
import { Spacing } from '@/constants/theme';
import { useTheme } from '@/hooks/use-theme';

export default function LoginScreen() {
  const router = useRouter();
  const theme = useTheme();

  return (
    <ScreenPlaceholder title="로그인·회원가입">
      {/* 임시 버튼. replace는 로그인 화면을 채팅으로 교체하므로 뒤로 가기로 돌아오지 않음 */}
      <Pressable
        accessibilityRole="button"
        onPress={() => router.replace('/chat')}
        style={[styles.button, { backgroundColor: theme.backgroundSelected }]}>
        <ThemedText>채팅으로 들어가기 (임시)</ThemedText>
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
});
