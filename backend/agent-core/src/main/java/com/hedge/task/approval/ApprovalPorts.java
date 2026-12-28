package com.hedge.task.approval;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

// 다른 티켓의 구현을 쓸 때 꺼냄. 없으면 예외가 나서 트랜잭션이 취소됨
@Component
@RequiredArgsConstructor
class ApprovalPorts {

    private final ObjectProvider<ApprovalTasks> tasks;
    private final ObjectProvider<ApprovalPlans> plans;
    private final ObjectProvider<ApprovalRejection> rejection;
    private final ObjectProvider<ApprovalSites> sites;
    private final ObjectProvider<ApprovalBrowser> browser;

    ApprovalTasks tasks() {
        return tasks.getObject();
    }

    ApprovalPlans plans() {
        return plans.getObject();
    }

    ApprovalRejection rejection() {
        return rejection.getObject();
    }

    ApprovalSites sites() {
        return sites.getObject();
    }

    ApprovalBrowser browser() {
        return browser.getObject();
    }
}
