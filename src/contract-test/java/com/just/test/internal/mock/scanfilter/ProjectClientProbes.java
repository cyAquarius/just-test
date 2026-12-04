package com.just.test.internal.mock.scanfilter;

import com.just.test.annotation.JustMock;
import com.just.test.internal.mock.scanfilter.app.ScanApplications;
import com.just.test.internal.mock.scanfilter.projectfixtures.ReviewClient;
import org.springframework.test.context.ContextConfiguration;

public final class ProjectClientProbes {
    private ProjectClientProbes() {
    }

    @ContextConfiguration(classes = ScanApplications.ProjectExcludeApplication.class)
    public static class Excluded {
        @JustMock
        private ReviewClient reviewClient;
    }

    @ContextConfiguration(classes = ScanApplications.ProjectPlainApplication.class)
    public static class Plain {
        @JustMock
        private ReviewClient reviewClient;
    }
}
