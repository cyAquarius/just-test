package com.just.test.internal.mock.review.qualifierorder.plain;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.internal.mock.review.qualifierorder.QualifierOrderApplication;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.test.context.ContextConfiguration;

@JustTest
@ContextConfiguration(classes = QualifierOrderApplication.class)
public class PlainQualifierCases implements JustTestLifecycle {

    @CaseSource
    void runsWithoutQualifierField(CaseContext context) {
    }
}
