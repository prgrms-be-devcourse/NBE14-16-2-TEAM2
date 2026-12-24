import { Pressable, StyleSheet, View } from 'react-native';

import type { Decision, PlanPayload } from '@/chat/messages';
import { FieldList } from '@/components/field-list';
import { MessageCard } from '@/components/message-card';
import { ThemedText } from '@/components/themed-text';
import { Spacing } from '@/constants/theme';
import { useTheme } from '@/hooks/use-theme';

type PlanCardProps = {
  content: string;
  payload: PlanPayload;
  isWaiting: boolean; // 승인을 기다리는 중인지. 아니면 버튼을 끔
  onDecide: (decision: Decision, planVersion: number) => void;
};

// 승인 카드. 승인하기 전에 어디에 무엇을 제출하는지 보여 줌
// TODO 빈칸 2-1: 아래 괄호 안의 isWaiting 옆에 onDecide를 추가해 꺼내기
export function PlanCard({ content, payload, isWaiting, onDecide }: PlanCardProps) {
  const theme = useTheme();
  const buttonStyle = [
    styles.button,
    { backgroundColor: theme.backgroundSelected, opacity: isWaiting ? 1 : 0.5 },
  ];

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


      <View style={styles.buttons}>
        <Pressable
          accessibilityRole="button"
          disabled={!isWaiting}
          onPress={() => onDecide('REJECT', payload.planVersion)}
          style={buttonStyle}>
          <ThemedText>거절</ThemedText>
        </Pressable>
        <Pressable
          accessibilityRole="button"
          disabled={!isWaiting}
          onPress={() => onDecide('APPROVE', payload.planVersion)}
          style={buttonStyle}>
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
  },
});
