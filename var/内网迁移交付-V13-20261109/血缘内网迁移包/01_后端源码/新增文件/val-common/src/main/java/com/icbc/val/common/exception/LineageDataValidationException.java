package com.icbc.val.common.exception;

import com.icbc.val.common.error.LineageErrorCode;
import com.icbc.val.common.exception.LineageBizException;
import com.icbc.val.domain.model.lineage.LineageIssue;
import java.util.List;

public class LineageDataValidationException extends LineageBizException {

    private final List<LineageIssue> issues;

    public LineageDataValidationException(List<LineageIssue> issues) {
        super(LineageErrorCode.INVALID_DATA, issues.isEmpty() ? "Invalid lineage data" : issues.get(0).message());
        this.issues = List.copyOf(issues);
    }

    public List<LineageIssue> getIssues() {
        return issues;
    }
}
