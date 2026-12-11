package cn.team.integration;

import cn.team.integration.Models.Approval;

public interface FeishuClient {
    Approval getApproval(String instanceId);
}
