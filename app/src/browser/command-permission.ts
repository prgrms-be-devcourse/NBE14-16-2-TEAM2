import type { ActiveTask } from '@/api/messages';
import type { AllowedSite } from '@/api/sites';
import type { CommandPermission } from '@/browser/check-command';
import type { Command } from '@/browser/page-script';

// 앱이 명령을 받으러 가야 하는 작업인지. 사용자의 답이나 승인을 기다리는 작업에는 명령이 없음 (공통 계약 02)
export function mayHaveCommand(task: ActiveTask): boolean {
  return isRunning(task) || task.reconciliationRequired;
}

// 화면에 보여 줄 일. key는 일을 구분하는 값
export type Work = {
  key: string;
  taskId: number;
  isWaitingForUser: boolean;
  isChecking: boolean; // 이미 보낸 쓰기가 반영됐는지 확인하는 중인지. 새로 실행하는 것이 아님
  canStop: boolean; // 비서가 일하는 중이라 멈출 수 있는지
};

// 지금 하는 일. 명령이 있을 작업이 없으면 null
// 반영됐는지 모르는 작업은 확인될 때까지 목록에 남으므로, 진행 중인 작업과 사용자를 기다리는 작업보다 뒤에 고름
// 진행 중인 작업이 여럿이면 지금 페이지를 연 작업(openTaskId)을 고름
// 사용자가 멈춘 작업은 다른 일이 없을 때만 고름. 먼저 고르면 진행 중인 작업의 [멈춤]이 가려짐
// 앱이 응답하지 않아 멈춘 작업은 findHeldTasks로 따로 보여 주므로 고르지 않음
export function toWork(
  activeTasks: ActiveTask[],
  openTaskId: number | null = null,
  isStopped: (taskId: number) => boolean = () => false,
): Work | null {
  const candidates = activeTasks.filter(
    (candidate) => mayHaveCommand(candidate) && candidate.status !== 'AWAITING_APP',
  );
  if (candidates.length === 0) {
    return null;
  }
  const running = candidates.filter(
    (candidate) =>
      !isWaitingForUser(candidate) &&
      !candidate.reconciliationRequired &&
      !isStopped(candidate.taskId),
  );
  const task =
    running.find((candidate) => candidate.taskId === openTaskId) ??
    running.at(0) ??
    activeTasks.findLast(isWaitingForUser) ??
    candidates[0];
  return {
    key: `${task.taskId}:${task.planVersion}:${toStep(task)}`,
    taskId: task.taskId,
    isWaitingForUser: isWaitingForUser(task),
    isChecking: task.reconciliationRequired && !isWaitingForUser(task),
    canStop: isRunning(task),
  };
}

// 지금 하는 일(work)과 따로 보여 줄 멈춘 작업. 앱이 응답하지 않아 멈췄거나, 사용자가 멈췄는데 서버에서는 진행 중인 작업
export function findHeldTasks(
  activeTasks: ActiveTask[],
  work: Work | null,
  isStopped: (taskId: number) => boolean,
): ActiveTask[] {
  return activeTasks.filter(
    (task) =>
      task.status === 'AWAITING_APP' ||
      (isRunning(task) && isStopped(task.taskId) && task.taskId !== work?.taskId),
  );
}

// 같은 작업이어도 제안을 만들 때(read), 승인한 뒤 실행할 때(write), 사용자를 기다릴 때(wait)는 다른 일로 봄
function toStep(task: ActiveTask): string {
  if (isWaitingForUser(task)) {
    return 'wait';
  }
  return task.status === 'PLANNING' ? 'read' : 'write';
}

// 반영됐는지 확인하는 중이어도 사용자의 답이나 승인이 필요할 수 있음
function isWaitingForUser({ status }: ActiveTask): boolean {
  return status === 'AWAITING_INPUT' || status === 'AWAITING_APPROVAL';
}

function isRunning({ status }: ActiveTask): boolean {
  return status === 'PLANNING' || status === 'APPROVED' || status === 'EXECUTING';
}

// 사용자가 대화 보기나 브라우저 보기를 누른 기록
export type ViewChoice = { workKey: string; isBrowser: boolean };

// 브라우저를 앞에 보여 줄지. 사용자가 고른 화면은 그 일에만 적용하고,
// 고르지 않았으면 앱이 조작할 때는 브라우저를, 사용자를 기다릴 때는 대화를 보여 줌
export function isBrowserFirst(work: Work, choice: ViewChoice | null): boolean {
  return choice?.workKey === work.key ? choice.isBrowser : !work.isWaitingForUser;
}

// 서버의 작업 상태로 승인 정보를 만듦
// planVersion은 승인을 기다리는 제안의 버전일 수도 있으므로, 승인한 뒤의 상태일 때만 승인한 버전으로 봄
export function toPermission(
  taskId: number,
  activeTasks: ActiveTask[],
  allowedOrigins: string[],
): CommandPermission {
  const task = activeTasks.find((activeTask) => activeTask.taskId === taskId);
  const isApproved =
    task !== undefined &&
    (task.status === 'APPROVED' || task.status === 'EXECUTING') &&
    !task.reconciliationRequired;
  return isApproved
    ? { taskId, approvedPlanVersion: task.planVersion, allowedOrigins }
    : { taskId: null, approvedPlanVersion: null, allowedOrigins };
}

type PermissionSource = {
  getActiveTasks: () => Promise<ActiveTask[]>;
  getAllowedSites: () => Promise<AllowedSite[]>;
  isCommandStopped: (command: Command) => boolean; // 사용자가 멈춰서 실행하지 않을 명령인지
};

// 명령을 실행하기 직전에 서버에서 조회. 그사이 작업을 취소하거나 사이트 허용을 해제했을 수 있으므로 저장해 두지 않음
// 하나라도 조회하지 못하면 Error 발생. 허용하지 않은 것으로 답하면 명령이 실패로 끝나 다시 시도할 수 없음
export async function fetchPermission(
  command: Command,
  { getActiveTasks, getAllowedSites, isCommandStopped }: PermissionSource,
): Promise<CommandPermission> {
  const [activeTasks, sites] = await Promise.all([
    command.isWrite ? getActiveTasks() : [], // 읽기는 승인이 필요 없음
    getAllowedSites(),
  ]);
  // 페이지를 기다리거나 조회하는 동안 [멈춤]을 눌렀을 수 있음. 아직 시작하지 않았으므로 결과를 보내지 않음
  if (isCommandStopped(command)) {
    throw new Error('사용자가 멈춘 작업이에요.');
  }
  return toPermission(
    command.taskId,
    activeTasks,
    sites.map((site) => site.siteOrigin),
  );
}
