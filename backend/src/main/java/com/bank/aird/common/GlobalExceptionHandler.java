package com.bank.aird.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * 全局异常处理器，统一转换为 {code, message, data}。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusiness(BusinessException ex) {
        HttpStatus status = switch (ex.getCode()) {
            case 403 -> HttpStatus.FORBIDDEN;
            case 404 -> HttpStatus.NOT_FOUND;
            case 409 -> HttpStatus.CONFLICT;
            // P0-2 / A4：Skill 模板完整性拒绝。请求本身合法，是服务端那条配置与自己的上传记录
            // 不一致——落到 default -> 400 会和"你参数传错了"混在一起，用户与监控都认不出来。
            case 422 -> HttpStatus.UNPROCESSABLE_ENTITY;
            case 429 -> HttpStatus.TOO_MANY_REQUESTS;
            // v1.2：AI 上游故障必须与"请求参数不合法"区分开。
            // 502 = 上游返回了不可用产物（解析未收敛/被截断）；503 = 上游不可达（网络/限流/5xx/超时）。
            // 若继续落到 default -> 400，用户会看到"请求参数不合法"，与真实原因完全相反。
            case 502 -> HttpStatus.BAD_GATEWAY;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(ApiResponse.error(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        return ResponseEntity.badRequest().body(ApiResponse.error(400, msg));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(403, "无权限执行该操作"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUpload(MaxUploadSizeExceededException ex) {
        return ResponseEntity.badRequest().body(ApiResponse.error(400, "文件大小超出限制（20MB）"));
    }

    /**
     * 静态资源未找到（Spring 6.1+ 的 {@code ResourceHttpRequestHandler} 会抛 NoResourceFoundException）。
     *
     * <p>一体化部署后前端静态资源由本进程从 {@code classpath:/static/} 提供，缺失的 js/css
     * 或未知静态路径应返回 404；若不单独处理，会被下方兜底分支转成 500 并打 ERROR 堆栈，
     * 干扰排障（例如把"前端产物没打进 jar"误判为后端异常）。此处只影响静态资源解析失败，
     * 不改变任何业务接口的异常语义（业务接口仍走 BusinessException 分支）。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(NoResourceFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(404, "资源不存在"));
    }

    /**
     * HTTP 方法不支持（如 {@code GET /api/v1/auth/login}，该接口仅声明 POST）→ <b>405</b>。
     *
     * <p>Spring MVC 抛 {@link HttpRequestMethodNotSupportedException}；若不单独处理，会落到
     * 下方 {@link #handleGeneric} 兜底分支被误报为 500「系统内部错误」，掩盖真实的调用方用法错误。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        Set<HttpMethod> supported = ex.getSupportedHttpMethods();
        String allowed = (supported == null || supported.isEmpty())
                ? "（未声明）"
                : supported.stream().map(HttpMethod::name).collect(Collectors.joining(", "));
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.error(405, "请求方法不支持：" + ex.getMethod() + "，允许的方法：" + allowed));
    }

    /**
     * 缺少必填查询参数（如 {@code GET /api/v1/templates} 未传 {@code type}）→ <b>400</b>。
     *
     * <p>这是纯粹的客户端入参错误，改造前被兜底分支打成 500，会误导排障。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParameter(MissingServletRequestParameterException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.error(400, "缺少必填请求参数：" + ex.getParameterName()));
    }

    /**
     * 参数类型不匹配（如 {@code /api/v1/requirements/NaN/detail} 的路径变量无法转成 Long）→ <b>400</b>。
     *
     * <p>同理属于客户端传参错误，不应报 500。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleArgumentTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String value = ex.getValue() == null ? "null" : String.valueOf(ex.getValue());
        return ResponseEntity.badRequest()
                .body(ApiResponse.error(400, "请求参数类型不合法：" + ex.getName() + "=" + value));
    }

    /**
     * 请求体无法解析（非法 JSON / 枚举值非法 / 必填 body 缺失）→ <b>400</b>。
     *
     * <p>验收 D1：改造前该异常落到 {@link #handleGeneric} 被误报 500「系统内部错误」，
     * 让调用方的报文错误看起来像服务端故障。Spring MVC 在
     * {@code RequestResponseBodyMethodProcessor} 反序列化失败时抛
     * {@link HttpMessageNotReadableException}，属纯客户端入参错误，归 400 才准确。</p>
     *
     * <p>不把 Jackson 原始解析细节（字段名/行号）透给调用方：只提示「请求体格式错误」，
     * 详细原因保留在 debug 日志里，避免把内部报文结构暴露到响应中。</p>
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleMessageNotReadable(HttpMessageNotReadableException ex) {
        log.debug("Malformed request body: {}", ex.getMessage());
        return ResponseEntity.badRequest()
                .body(ApiResponse.error(400, "请求体格式错误：无法解析为合法的 JSON 或字段取值非法"));
    }

    /**
     * 非法参数（如枚举 {@code TemplateType.valueOf("WORD")} 失败）→ <b>400</b>。
     *
     * <p><b>纳入 400 的判断依据（不放宽任何业务语义）：</b>
     * <ol>
     *   <li>本项目的「业务语义错误」一律用 {@link BusinessException}（携带业务码 400/403/404/409/429）
     *       表达，由上方 {@link #handleBusiness} 处理；Spring 的异常匹配「更具体的类型优先」，
     *       本方法不会拦截任何 BusinessException，业务码路径完全不变；</li>
     *   <li>全仓 {@code throw new IllegalArgumentException} 仅 4 处（去重后）：
     *       {@code MockAiService}/{@code AutoLoopOrchestrator} 的「非自闭环阶段」校验、
     *       {@code MergedStageEnum.fromOrder} 的非法阶段序号、{@code CredentialCryptoService}
     *       的 null 入参断言。<b>前三者均由客户端参数驱动</b>（阶段/序号来自请求），归 400 才准确；
     *       后者的 null 入参在调用前已由 {@code GitCredentialService.bind} 用
     *       {@code BusinessException(400, "凭据明文不能为空")} 拦截，正常链路不可达；</li>
     *   <li>因此本方法只是把「客户端传错参数」的状态码从 500 修正为 400，未改变任何业务码语义，
     *       也未降低服务端内部错误的可见性（内部错误仍抛其他异常 → 500 兜底）。</li>
     * </ol>
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.error(400, "请求参数不合法：" + ex.getMessage()));
    }

    /**
     * 请求体类型不受支持（如给 multipart 接口发 {@code application/x-www-form-urlencoded}）→ <b>415</b>。
     *
     * <p>与上面几个 handler 同族：都是「调用方用法错误」被兜底成 500，让调用方以为服务端挂了。
     * 典型现场是 {@code POST /requirements/{id}/reports/ingest}（{@code consumes} 只声明
     * {@code multipart/form-data}）：用 curl/Postman 忘了选 form-data，报文里其实是 urlencoded，
     * Spring 在进入控制器之前就抛 {@link HttpMediaTypeNotSupportedException}，旧代码回
     * 「500 系统内部错误：Content-Type ... is not supported」——用户会去查服务端日志，
     * 而真正要改的是他手里的请求。</p>
     *
     * <p>message 里点名本接口可受理的类型，让调用方照着改；不暴露 Spring 的原始异常文案。</p>
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        String got = ex.getContentType() == null ? "未声明" : ex.getContentType().toString();
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiResponse.error(415, "请求 Content-Type 不受支持（收到 " + got
                        + "）：本接口只受理 multipart/form-data"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneric(Exception ex) {
        log.error("Unhandled exception", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(500, "系统内部错误：" + ex.getMessage()));
    }
}
