import type { Decision, Message } from '@/chat/messages';
import { HandoffCard } from '@/components/handoff-card';
import { MessageBubble } from '@/components/message-bubble';
import { PlanCard } from '@/components/plan-card';
import { QuestionCard } from '@/components/question-card';
import { ResultCard } from '@/components/result-card';
import { SitePermissionCard } from '@/components/site-permission-card';

type MessageItemProps = {
  message: Message;
  isWaiting: boolean; // 사용자의 답이나 승인을 기다리는 카드인지
  onDecide: (decision: Decision, planVersion: number) => void;
  onAnswer: (optionId: string) => void;
};

// 메시지 하나. type을 보고 어떤 모양으로 보여 줄지 고름
export function MessageItem({ message, isWaiting, onDecide, onAnswer }: MessageItemProps) {
  switch (message.type) {
    case 'QUESTION':
      return (
        <QuestionCard
          content={message.content}
          payload={message.payload}
          isWaiting={isWaiting}
          onAnswer={onAnswer}
        />
      );
    case 'SITE_PERMISSION':
      return (
        <SitePermissionCard payload={message.payload} isWaiting={isWaiting} onAnswer={onAnswer} />
      );
    case 'HANDOFF':
      return (
        <HandoffCard
          content={message.content}
          payload={message.payload}
          isWaiting={isWaiting}
          onAnswer={onAnswer}
        />
      );
    case 'PLAN':
      return (
        <PlanCard
          content={message.content}
          payload={message.payload}
          isWaiting={isWaiting}
          onDecide={onDecide}
        />
      );
    case 'RESULT':
      return <ResultCard content={message.content} payload={message.payload} />;
    default:
      return <MessageBubble role={message.role} content={message.content} />;
  }
}
