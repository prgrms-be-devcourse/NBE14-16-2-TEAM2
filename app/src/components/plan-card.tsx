import { Pressable, StyleSheet, View } from 'react-native';

import type { PlanPayload } from '@/chat/messages';
import { FieldList } from '@/components/field-list';
import { MessageCard } from '@/components/message-card';
import { ThemedText } from '@/components/themed-text';
import { Spacing } from '@/constants/theme';
import { useTheme } from '@/hooks/use-theme';

type PlanCardProps = {
  content: string;
  payload: PlanPayload;
};

// 승인 카드. 승인하기 전에 어디에 무엇을 제출하는지 보여 줌
export function PlanCard({ content, payload }: PlanCardProps) {
  const theme = useTheme();
  const buttonStyle = [styles.button, { backgroundColor: theme.backgroundSelected }];

  return (
    <MessageCard content={content} title={payload.title}>
      <View>
        <ThemedText type="smallBold">제출 대상: {payload.target}</ThemedText>
        <ThemedText type="small" themeColor="textSecondary">
          {payload.siteOrigin}
        </ThemedText>
      </View>

      <FieldList fields={payload.fields} />

      <ThemedText type="small" themeColor="textSecondary">
        이유: {payload.reason}
      </ThemedText>

      {/* 아직 모양만 있음. 2단계에서 누르면 동작하게 연결 */}
      <View style={styles.buttons}>
        <Pressable accessibilityRole="button" disabled style={buttonStyle}>
          <ThemedText>거절</ThemedText>
        </Pressable>
        <Pressable accessibilityRole="button" disabled style={buttonStyle}>
          <ThemedText>승인</ThemedText>
        </Pressable>
      </View>
    </MessageCard>
  );
}

const styles = StyleSheet.create({
  buttons: {
    flexDirection: 'row',
    gap: Spacing.two,
  },
  button: {
    flex: 1,
    alignItems: 'center',
    paddingVertical: Spacing.two,
    borderRadius: Spacing.two,
    opacity: 0.5,
  },
});
