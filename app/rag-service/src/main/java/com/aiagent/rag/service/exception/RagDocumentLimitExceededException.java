package com.aiagent.rag.service.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** 文档请求或分块结果超过入库容量上限。 */
@ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
public class RagDocumentLimitExceededException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RagDocumentLimitExceededException(String message) {
        super(message);
    }
}
