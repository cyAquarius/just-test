package com.just.test.internal.mock.review.qualifierorder.wrong;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustMock;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.internal.mock.review.qualifierorder.QualifierOrderApplication;
import com.just.test.internal.mock.review.qualifierorder.fixtures.ColorClient;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.ContextConfiguration;

@JustTest
@ContextConfiguration(classes = QualifierOrderApplication.class)
public class WrongQualifierCases implements JustTestLifecycle {

    @JustMock
    @Qualifier("green")
    private ColorClient client;

    @CaseSource
    void rejectsUnknownQualifier(CaseContext context) {
        client.color();
    }
}
