package com.just.test.internal.mock.scanfilter.other;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustMock;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.internal.mock.scanfilter.app.ScanApplications;
import com.just.test.internal.mock.scanfilter.fixtures.excluded.OtherClient;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.test.context.ContextConfiguration;

import static org.junit.jupiter.api.Assertions.assertNull;

@JustTest
@ContextConfiguration(classes = ScanApplications.ExcludeByTypeApplication.class)
public class OtherClientCases implements JustTestLifecycle {

    @JustMock
    private OtherClient otherClient;

    @CaseSource
    void bindsReplacement(CaseContext caseContext) {
        assertNull(otherClient.ping());
    }
}
