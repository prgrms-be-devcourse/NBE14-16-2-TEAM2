import type { HandoffPayload } from '@/chat/messages';
import { MessageCard } from '@/components/message-card';
import { OptionButtons } from '@/components/option-buttons';
import { ThemedText } from '@/components/themed-text';

type HandoffCardProps = {
  content: string;
  payload: HandoffPayload;
  isWaiting: boolean;
  onAnswer: (optionId: string) => void;
};

// BLOCKED는 접속이 막혔을 때뿐 아니라 제출 대상을 확인하지 못했을 때도 오므로 이유를 단정하지 않음
const TITLES: Record<HandoffPayload['reason'], string> = {
  LOGIN: '직접 로그인해 주세요',
  VERIFICATION: '직접 본인 인증을 해 주세요',
  CAPTCHA: '직접 자동 입력 방지를 풀어 주세요',
  PAYMENT: '직접 결제해 주세요',
  BLOCKED: '직접 진행해 주세요',
};

// 직접 하기 카드. 사용자가 사이트에서 할 일을 마치고 [계속]을 누름
export function HandoffCard({ content, payload, isWaiting, onAnswer }: HandoffCardProps) {
  return (
    <MessageCard content={content} title={TITLES[payload.reason] ?? TITLES.BLOCKED}>
      <ThemedText type="small" themeColor="textSecondary">
        {payload.siteOrigin}
      </ThemedText>
      <OptionButtons options={payload.options} isWaiting={isWaiting} onAnswer={onAnswer} />
    </MessageCard>
  );
}
