package top.mddata.base.event.api;

/**
 * 事件发布与当前事务的关系。
 */
public enum PublishPhase {

    /** 立即发布，不等待事务提交；事务后续回滚不会撤回已发布事件。 */
    IMMEDIATE,

    /** 存在事务时在提交后发布，回滚则不发布；不存在事务时立即发布。 */
    AFTER_COMMIT_OR_IMMEDIATE,

    /** 必须存在事务，并在事务提交后发布；不存在事务时快速失败。 */
    AFTER_COMMIT_REQUIRED
}
