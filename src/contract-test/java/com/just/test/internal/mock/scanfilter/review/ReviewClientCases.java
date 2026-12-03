package com.just.test.internal.mock.scanfilter.review;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustMock;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.internal.mock.scanfilter.app.ScanApplications;
import com.just.test.internal.mock.scanfilter.fixtures.excluded.ReviewClient;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.test.context.ContextConfiguration;

import static org.junit.jupiter.api.Assertions.assertNull;

@JustTest
@ContextConfiguration(classes = ScanApplications.ExcludeByTypeApplication.class)
public class ReviewClientCases implements JustTestLifecycle {

    @JustMock
    private ReviewClient reviewClient;

    @CaseSource
    void bindsReplacement(CaseContext caseContext) {
        assertNull(reviewClient.ping());
    }
}
