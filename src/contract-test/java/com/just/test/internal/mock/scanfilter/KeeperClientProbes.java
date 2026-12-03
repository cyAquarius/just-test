package com.just.test.internal.mock.scanfilter;

import com.just.test.annotation.JustMock;
import com.just.test.internal.mock.scanfilter.app.ScanApplications;
import com.just.test.internal.mock.scanfilter.fixtures.excluded.ReviewClient;
import com.just.test.internal.mock.scanfilter.fixtures.keeper.OtherClient;
import org.springframework.test.context.ContextConfiguration;

public final class KeeperClientProbes {
    private KeeperClientProbes() {
    }

    @ContextConfiguration(classes = ScanApplications.KeeperApplication.class)
    public static class Review {
        @JustMock
        private ReviewClient reviewClient;
    }

    @ContextConfiguration(classes = ScanApplications.KeeperApplication.class)
    public static class Other {
        @JustMock
        private OtherClient otherClient;
    }

    @ContextConfiguration(classes = ScanApplications.ExcludeByRegexApplication.class)
    public static class RegexReview {
        @JustMock
        private ReviewClient reviewClient;
    }

    @ContextConfiguration(classes = ScanApplications.ExcludeByRegexApplication.class)
    public static class RegexOther {
        @JustMock
        private OtherClient otherClient;
    }

    @ContextConfiguration(classes = ScanApplications.CustomFilterApplication.class)
    public static class CustomOther {
        @JustMock
        private OtherClient otherClient;
    }
}
