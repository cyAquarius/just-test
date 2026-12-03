package com.just.test.internal.mock.scanfilter;

import com.just.test.annotation.JustMock;
import com.just.test.internal.mock.scanfilter.app.ScanApplications;
import com.just.test.internal.mock.scanfilter.fixtures.excluded.OtherClient;
import com.just.test.internal.mock.scanfilter.fixtures.excluded.ReviewClient;
import org.springframework.test.context.ContextConfiguration;

public final class ExcludedClientProbes {
    private ExcludedClientProbes() {
    }

    @ContextConfiguration(classes = ScanApplications.ExcludeByTypeApplication.class)
    public static class Review {
        @JustMock
        private ReviewClient reviewClient;
    }

    @ContextConfiguration(classes = ScanApplications.ExcludeByTypeApplication.class)
    public static class Other {
        @JustMock
        private OtherClient otherClient;
    }
}
