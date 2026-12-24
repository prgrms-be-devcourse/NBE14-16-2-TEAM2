import type { Decision, Message } from '@/chat/messages';
import { MessageBubble } from '@/components/message-bubble';
import { PlanCard } from '@/components/plan-card';
import {ResultCard} from "@/components/result-card";

type MessageItemProps = {
  message: Message;
  isWaiting: boolean;
  onDecide: (decision: Decision, planVersion: number) => void;
};

// 메시지 하나. type을 보고 어떤 모양으로 보여 줄지 고름
export function MessageItem({ message, isWaiting, onDecide }: MessageItemProps) {

  switch(message.type){
    case 'PLAN' : return (
      <PlanCard
        content={message.content}
        payload={message.payload}
        isWaiting={isWaiting}
        onDecide={onDecide}
      />
    );
    case 'RESULT' : return <ResultCard content={message.content} payload={message.payload} />;
    default : return <MessageBubble role={message.role} content={message.content} />;
  }

}
