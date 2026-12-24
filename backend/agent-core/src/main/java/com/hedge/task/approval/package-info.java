/**
 * B 담당: 제안의 저장과 승인, 승인 전 쓰기 차단, 결과 카드.
 *
 * <p>잠금 순서는 devices → tasks → site_permissions → planned_actions → browser_commands. 같은 행을 함께 잠그는 코드는
 * 이 순서를 지켜야 교착이 없음. 잠근 상태에서 모델이나 외부 서비스를 부르지 않음.
 *
 * <p>작업과 제안의 저장, 화면과 명령, 사이트 권한은 {@link com.hedge.task.approval.ApprovalTasks},
 * {@link com.hedge.task.approval.ApprovalPlans}, {@link com.hedge.task.approval.ApprovalBrowser},
 * {@link com.hedge.task.approval.ApprovalSites}의 구현을 사용함. 구현이 없으면 예외가 나고 아무것도 저장되지 않음.
 */
package com.hedge.task.approval;
