/*
 * Copyright 2026 mumu
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.oncall.alert.platform;

import io.oncall.common.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
public class ApiErrors {
  private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

  @ExceptionHandler(BusinessException.class)
  ResponseEntity<?> business(BusinessException e, HttpServletRequest request) {
    return ResponseEntity.status(e.status())
        .body(ApiResponse.of(e.code(), e.getMessage(), e.details(), RequestContext.id(request)));
  }

  @ExceptionHandler({
    MethodArgumentNotValidException.class,
    ConstraintViolationException.class,
    HttpMessageNotReadableException.class,
    HandlerMethodValidationException.class,
    IllegalArgumentException.class
  })
  ResponseEntity<?> validation(Exception e, HttpServletRequest request) {
    return error(400, "VALIDATION_FAILED", "请求字段或格式不合法", request);
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  ResponseEntity<?> multipartLimit(MaxUploadSizeExceededException e, HttpServletRequest request) {
    return error(413, "DOCUMENT_TOO_LARGE", "文档上传请求超过大小上限", request);
  }

  @ExceptionHandler(DataAccessException.class)
  ResponseEntity<?> database(DataAccessException e, HttpServletRequest request) {
    LOG.error("数据库操作失败 type={}", e.getClass().getSimpleName());
    return error(503, "PERSISTENCE_UNAVAILABLE", "持久化暂不可用，请稍后重试", request);
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<?> unexpected(Exception e, HttpServletRequest request) {
    if (e instanceof org.springframework.web.ErrorResponse response)
      return error(
          response.getStatusCode().value(), "HTTP_REQUEST_REJECTED", "请求路径、方法或媒体类型不受支持", request);
    LOG.error("请求执行失败 type={}", e.getClass().getSimpleName());
    return error(500, "INTERNAL_ERROR", "请求处理失败", request);
  }

  static ResponseEntity<?> error(
      int status, String code, String message, HttpServletRequest request) {
    return ResponseEntity.status(status)
        .body(ApiResponse.of(code, message, null, RequestContext.id(request)));
  }
}
