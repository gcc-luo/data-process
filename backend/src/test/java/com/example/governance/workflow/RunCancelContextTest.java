package com.example.governance.workflow;

import org.junit.jupiter.api.Test;
import java.sql.Statement;
import static org.mockito.Mockito.*;

class RunCancelContextTest {
    @Test void statementRegisteredAfterCancellationIsImmediatelyCancelled() throws Exception {
        var cancel = new RunCancelContext();
        var statement = mock(Statement.class);
        cancel.cancel();
        cancel.register(statement);
        verify(statement).cancel();
    }
}
