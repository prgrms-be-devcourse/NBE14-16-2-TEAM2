import type { SitePermissionPayload } from '@/chat/messages';
import { MessageCard } from '@/components/message-card';
import { OptionButtons } from '@/components/option-buttons';
import { ThemedText } from '@/components/themed-text';

type SitePermissionCardProps = {
  payload: SitePermissionPayload;
  isWaiting: boolean;
  onAnswer: (optionId: string) => void;
};

// 사이트 허용 카드. 읽은 글이 어디로 가는지 항상 알려야 하므로, 서버의 글(content)에 맡기지 않고 앱에 적어 둠 (공통 계약 03)
export function SitePermissionCard({ payload, isWaiting, onAnswer }: SitePermissionCardProps) {
  return (
    <MessageCard content="이 사이트를 열어도 될까요?" title={payload.siteOrigin}>
      <ThemedText type="small">
        이 사이트에서 읽은 글이 햇지 서버와 AI 모델 공급자에 전달됩니다.
      </ThemedText>
      <OptionButtons options={payload.options} isWaiting={isWaiting} onAnswer={onAnswer} />
    </MessageCard>
  );
}
