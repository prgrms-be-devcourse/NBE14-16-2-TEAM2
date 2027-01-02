import { Pressable, StyleSheet, View } from 'react-native';

import type { Option } from '@/chat/messages';
import { ThemedText } from '@/components/themed-text';
import { Spacing } from '@/constants/theme';
import { useTheme } from '@/hooks/use-theme';

type OptionButtonsProps = {
  options: Option[];
  isWaiting: boolean; // 답을 기다리는 중인지. 아니면 버튼을 끔
  onAnswer: (optionId: string) => void;
};

// 카드의 선택지. 글이 길 수 있어 한 줄에 하나씩 보여 줌
export function OptionButtons({ options, isWaiting, onAnswer }: OptionButtonsProps) {
  const theme = useTheme();

  return (
    <View style={styles.options}>
      {options.map((option) => (
        <Pressable
          key={option.id}
          accessibilityRole="button"
          accessibilityState={{ disabled: !isWaiting }}
          disabled={!isWaiting}
          onPress={() => onAnswer(option.id)}
          style={[
            styles.button,
            { backgroundColor: theme.backgroundSelected, opacity: isWaiting ? 1 : 0.5 },
          ]}>
          <ThemedText>{option.label}</ThemedText>
        </Pressable>
      ))}
    </View>
  );
}

const styles = StyleSheet.create({
  options: {
    gap: Spacing.two,
  },
  button: {
    alignItems: 'center',
    paddingHorizontal: Spacing.three,
    paddingVertical: Spacing.two,
    borderRadius: Spacing.three,
  },
});
