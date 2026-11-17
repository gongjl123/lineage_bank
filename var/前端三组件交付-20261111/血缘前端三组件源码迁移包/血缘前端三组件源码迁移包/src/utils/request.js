import axios from 'axios';
import errorCode from '@/utils/errorCode.js';
import LineageResponse from '@/utils/lineage/services/response.js';
const request = axios.create({
  timeout: 20000,
  responseType: 'json',
  // JSON 格式异常时保留 HTTP 状态，后面的响应拦截器会将文本正文判为异常。
  transitional: {
    silentJSONParsing: true,
  },
  headers: {
    'Content-Type': 'application/json;charset=utf-8',
    'Cache-Control': 'no-cache',
  },
});

// 宿主已有统一 request 时直接复用；本文件不处理地址、端口或登录认证。
request.interceptors.request.use(
  (config) => {
    if (typeof FormData !== 'undefined' && config.data instanceof FormData) {
      // 由 Axios/浏览器根据实际 FormData 生成 multipart boundary，避免手工设置导致分隔符缺失。
      config.headers.delete('Content-Type');
    }
    return config;
  },
  (error) => Promise.reject(error),
);

/** 保留业务错误码和详情，供页面识别登录失效、导入校验失败及版本等待。 */
function responseError(response) {
  const decoded = LineageResponse.decode(response.data);
  const code = String(decoded.code ?? response.status);
  const error = LineageResponse.error(decoded, response.status, errorCode[code] || errorCode.default);
  error.code = code;
  error.response = response;
  error.retryable = false;
  if (code === '555' || response.status === 401) {
    error.loginExpired = true;
  }
  return error;
}
request.interceptors.response.use(
  (response) => {
    const body = response.data;
    const binary =
      ['blob', 'arraybuffer'].includes(response.config.responseType) ||
      response.headers.get('content-type')?.includes('application/octet-stream');
    if (binary) {
      return response;
    }
    if (!body || typeof body !== 'object') {
      const error = new Error('服务响应异常，请检查连接后重试。');
      Object.assign(error, {
        status: response.status,
        response,
        retryable: false,
      });
      throw error;
    }
    if (body.code != null && String(body.code) !== '0' && ('msg' in body || errorCode[body.code])) {
      throw responseError(response);
    }
    // 普通 API 调用沿用内网规范，返回原始 code/msg/result 包装体。
    // 版本一致性查询还需要响应头；rawResponse 只改变返回结构，不跳过错误检查。
    return response.config.rawResponse ? response : body;
  },
  (failure) => {
    if (axios.isCancel(failure)) {
      const error = new Error('请求已取消。');
      Object.assign(error, {
        name: 'AbortError',
        code: 'ERR_CANCELED',
        retryable: false,
      });
      return Promise.reject(error);
    }
    const timeout = ['ECONNABORTED', 'ETIMEDOUT'].includes(failure.code);
    // 某些适配器在收到响应头后才发生连接或正文中断，不能仅凭已有状态码判定业务结果。
    const incomplete = failure.response?.status >= 200 && failure.response?.status < 300;
    if (failure.response && !timeout && !incomplete) {
      return Promise.reject(responseError(failure.response));
    }
    const malformed = !incomplete && (failure.code === 'ERR_BAD_RESPONSE' || failure instanceof SyntaxError);
    const error = new Error(
      timeout
        ? '系统接口请求超时，请稍后重试。'
        : malformed
          ? '服务响应异常，请检查连接后重试。'
          : '后端接口连接异常，请检查连接后重试。',
    );
    Object.assign(error, {
      code: failure.code,
      retryable: !malformed,
      cause: failure,
    });
    return Promise.reject(error);
  },
);
export default request;
