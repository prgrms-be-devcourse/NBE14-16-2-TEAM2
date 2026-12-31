import type { QuestionPayload } from '@/chat/messages';
import { MessageCard } from '@/components/message-card';
import { OptionButtons } from '@/components/option-buttons';

type QuestionCardProps = {
  content: string;
  payload: QuestionPayload;
  isWaiting: boolean;
  onAnswer: (optionId: string) => void;
};

// 질문 카드. 선택지가 없는 질문이면 글만 보여 줌
export function QuestionCard({ content, payload, isWaiting, onAnswer }: QuestionCardProps) {
  return (
    <MessageCard content="햇지의 질문" title={content}>
      <OptionButtons options={payload.options} isWaiting={isWaiting} onAnswer={onAnswer} />
    </MessageCard>
  );
}
