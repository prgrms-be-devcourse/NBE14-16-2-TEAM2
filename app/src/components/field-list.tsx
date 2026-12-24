import { StyleSheet, View } from 'react-native';

import type { Field } from '@/chat/messages';
import { ThemedText } from '@/components/themed-text';
import { Spacing } from '@/constants/theme';

type FieldListProps = {
  fields: Field[];
};

// 카드 안의 값 목록. 서버가 준 순서대로 한 줄씩 표시
export function FieldList({ fields }: FieldListProps) {
  return (
    <View style={styles.list}>
      {fields.map((field) => (
        <ThemedText key={field.label}>
          {field.label}: {field.value}
        </ThemedText>
      ))}
    </View>
  );
}

const styles = StyleSheet.create({
  list: {
    gap: Spacing.one,
  },
});
