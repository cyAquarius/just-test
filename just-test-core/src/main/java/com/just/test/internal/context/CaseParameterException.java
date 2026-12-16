package com.just.test.internal.context;

/**
 * {@link com.just.test.context.CaseContext} 读取或转换参数失败。
 *
 * <p>继承 {@link IllegalArgumentException}，因此测试代码里原有的
 * {@code catch (IllegalArgumentException)} 仍然接得住。它不是业务异常：
 * 内置 {@code expect_exception} 校验不会把它或它的 cause 当成预期异常。</p>
 *
 * <p>位于 {@code internal}，不对消费方提供兼容承诺。</p>
 */
public class CaseParameterException extends IllegalArgumentException {

    public CaseParameterException(String message) {
        super(message);
    }

    public CaseParameterException(String message, Throwable cause) {
        super(message, cause);
    }
}
