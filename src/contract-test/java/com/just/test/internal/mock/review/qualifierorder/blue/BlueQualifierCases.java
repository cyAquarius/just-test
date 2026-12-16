package com.just.test.internal.mock.review.qualifierorder.blue;

import com.just.test.annotation.CaseSource;
import com.just.test.annotation.JustMock;
import com.just.test.annotation.JustTest;
import com.just.test.context.CaseContext;
import com.just.test.internal.mock.review.qualifierorder.QualifierOrderApplication;
import com.just.test.internal.mock.review.qualifierorder.fixtures.ColorClient;
import com.just.test.lifecycle.JustTestLifecycle;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.ContextConfiguration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

@JustTest
@ContextConfiguration(classes = QualifierOrderApplication.class)
public class BlueQualifierCases implements JustTestLifecycle {

    @JustMock
    @Qualifier("blue")
    private ColorClient client;

    @CaseSource
    void bindsBlue(CaseContext context) {
        when(client.color()).thenReturn("blue");
        assertEquals("blue", client.color());
    }
}
