package br.com.ia369.atendente.adapter.in.rest;

import br.com.ia369.atendente.application.StartCallUseCase;
import com.telnyx.sdk.errors.TelnyxException;
import com.telnyx.sdk.errors.TelnyxServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

@RestControllerAdvice
public class RestExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(RestExceptionHandler.class);

    @ExceptionHandler(StartCallUseCase.InvalidCallRequestException.class)
    public ProblemDetail handleInvalidCall(StartCallUseCase.InvalidCallRequestException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        detail.setTitle("Requisição de chamada inválida");
        return detail;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .collect(Collectors.joining("; "));
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, msg);
        detail.setTitle("Erro de validação");
        return detail;
    }

    @ExceptionHandler(TelnyxServiceException.class)
    public ProblemDetail handleTelnyxServiceException(TelnyxServiceException ex) {
        log.warn("Erro retornado pela API da Telnyx (status {}): {}", ex.statusCode(), ex.body(), ex);
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.body().toString());
        detail.setTitle("A API da Telnyx rejeitou a requisição (HTTP " + ex.statusCode() + ")");
        return detail;
    }

    @ExceptionHandler(TelnyxException.class)
    public ProblemDetail handleTelnyxException(TelnyxException ex) {
        log.warn("Falha de comunicação com a Telnyx: {}", ex.getMessage(), ex);
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.getMessage());
        detail.setTitle("Falha de comunicação com a Telnyx");
        return detail;
    }
}

