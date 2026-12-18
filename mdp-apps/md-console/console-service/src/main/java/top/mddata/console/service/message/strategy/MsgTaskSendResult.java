package top.mddata.console.service.message.strategy;

/**
 * 消息任务发送结果分类。
 *
 * @author henhen
 * @since 2026/12/15
 */
public enum MsgTaskSendResult {

    /**
     * 发送成功，任务已更新为 SUCCESS
     */
    SUCCESS,

    /**
     * 业务失败（接口返回失败），任务已更新为 FAIL，不自动重试
     */
    BUSINESS_FAIL,

    /**
     * 发送过程出现可重试异常，任务已更新为 FAIL 且接口日志落库，由调用方释放占位后触发重试
     */
    RETRYABLE_ERROR,

    /**
     * 永久性配置错误（任务/模板/接口配置缺失），任务已更新为 FAIL 且接口日志落库，释放占位但不自动重试
     */
    NON_RETRYABLE_ERROR
}
