package io.oncall.alert.knowledge.vector;

import io.oncall.common.BusinessException;

public class VectorUnavailableException extends BusinessException {
  public VectorUnavailableException(String code) {
    super(503, code, "向量服务暂不可用，请检查服务配置或稍后重试");
  }
}
