import type { ResultPayload } from '@/chat/messages';
import { FieldList } from '@/components/field-list';
import { MessageCard } from '@/components/message-card';
import { ThemedText } from '@/components/themed-text';

type ResultCardProps = {
  content: string;
  payload: ResultPayload;
};

// 결과 카드. 실행이 끝난 뒤 성공했는지와 제출한 값을 보여 줌
export function ResultCard({ content, payload }: ResultCardProps) {
  return (
    <MessageCard content={content} title={payload.title}>
      <ThemedText type="smallBold">{payload.status === 'DONE' ? '✅ 완료' : '❌ 실패'}</ThemedText>
      <FieldList fields={payload.fields} />
      <ThemedText type="small" themeColor="textSecondary">
        {payload.siteOrigin}
      </ThemedText>
    </MessageCard>
  );
}
