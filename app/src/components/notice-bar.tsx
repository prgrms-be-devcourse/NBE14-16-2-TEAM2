import { Pressable, StyleSheet } from 'react-native';

import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';

type NoticeBarProps = {
  text: string;
  action: string | null; // 버튼의 글자. 없으면 버튼을 표시하지 않음
  onPress: () => void;
  secondAction?: { label: string; onPress: () => void } | null; // 버튼이 하나 더 필요할 때
};

// 지금 하는 일이나 실패한 이유를 알리는 한 줄
export function NoticeBar({ text, action, onPress, secondAction = null }: NoticeBarProps) {
  return (
    <ThemedView accessibilityLiveRegion="polite" type="backgroundElement" style={styles.bar}>
      <ThemedText type="small" style={styles.text}>
        {text}
      </ThemedText>
      {action !== null && (
        <Pressable accessibilityRole="button" onPress={onPress} hitSlop={Spacing.two}>
          <ThemedText type="smallBold">{action}</ThemedText>
        </Pressable>
      )}
      {secondAction !== null && (
        <Pressable accessibilityRole="button" onPress={secondAction.onPress} hitSlop={Spacing.two}>
          <ThemedText type="smallBold">{secondAction.label}</ThemedText>
        </Pressable>
      )}
    </ThemedView>
  );
}

const styles = StyleSheet.create({
  bar: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: Spacing.three,
    padding: Spacing.three,
  },
  text: {
    flex: 1,
  },
});
