package com.ruoyi.gateway.handler;

import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.server.HandlerFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import com.ruoyi.common.core.exception.CaptchaException;
import com.ruoyi.common.core.web.domain.AjaxResult;
import com.ruoyi.gateway.service.ValidateCodeService;

import lombok.AllArgsConstructor;
import reactor.core.publisher.Mono;

/**
 * 验证码获取处理器（功能端点 / Functional Endpoint）
 * <p>
 * 实现 Spring WebFlux 的 {@link HandlerFunction} 接口，负责接收验证码请求
 * 并返回包含验证码图片（Base64）与 UUID 的响应。
 *
 * <h3>Q1: handle() 为什么返回 Mono<ServerResponse> 而不是 String？</h3>
 * <pre>
 * Mono<T> 是 Project Reactor 中表示"0 或 1 个元素的异步数据流"的类型：
 * ┌──────────────────────────────────────────────────────────────────┐
 * │  Mono  ≈ 异步版 Optional       Flux  ≈ 异步版 List              │
 * └──────────────────────────────────────────────────────────────────┘
 *
 * 不能返回 String 的根本原因：{@link HandlerFunction#handle(ServerRequest)} 接口签名
 * 强制要求返回 Mono<ServerResponse>，这是 WebFlux 的硬性契约，编译层面就不允许返回其他类型。
 *
 * 使用 Mono 的通用好处（WebFlux 全局设计意图）：
 *   1. 非阻塞 I/O —— 框架不会阻塞线程等待结果，线程可复用处理其他请求
 *   2. 背压（Backpressure）—— 当下游消费慢时，Reactor 可控速，防止内存溢出
 *   3. 声明式组合 —— 可通过 .map() / .flatMap() / .zip() 链式编排多个异步操作
 *   4. 资源效率 —— WebFlux 运行在少量 event-loop 线程上，高并发下比 Servlet 线程池更省资源
 *
 * 特别注意：本 Handler 中 createCaptcha() 实际是同步阻塞方法（Kaptcha 生成图片、
 * Base64 编码、Redis 写入均为同步操作），因此 Mono 的异步非阻塞优势在此并未真正发挥，
 * 只是做了包装以满足 WebFlux 类型系统要求。
 * </pre>
 *
 * <h3>Q2: 返回值中直接使用 AjaxResult，有必要设计成异步吗？</h3>
 * <pre>
 * "AjaxResult" 中的 "Ajax" ≠ 异步编程概念。它只是若依框架的一个 POJO 响应包装类
 * （继承 HashMap<String, Object>），用于统一 REST 接口返回格式：
 *   {"code":200, "msg":"操作成功", "data":{...}}
 *
 * 叫"Ajax"Result 纯粹是因为前端通过 AJAX（XMLHttpRequest / fetch）请求这个接口，
 * 它只是一个数据载体，与后端异步编程完全无关。
 *
 * 本 Handler 采用函数式端点方式放在 Spring Cloud Gateway 中，是因为：
 *   - Gateway 本身基于 WebFlux 构建，所有路由处理都在响应式环境中运行
 *   - 放在函数式端点中可复用 Gateway 统一的非阻塞线程模型处理请求接收和响应写出
 *   - 与 Gateway 中其他真正异步的过滤器（ValidateCodeFilter / AuthFilter）和谐共处
 * </pre>
 *
 * <h3>Q3: Service 层（ValidateCodeServiceImpl）做了什么？</h3>
 * <pre>
 * createCaptcha() 执行流程：
 *   1. 读配置 captchaEnabled —— 若禁用则直接返回空 AjaxResult
 *   2. 生成 UUID = IdUtils.simpleUUID()
 *   3. 根据 captchaType 生成验证码：
 *        "math" → 算术题（如 capStr="1+2=?", code="3"）
 *        "char" → 字符验证码（如 capStr=code="ABCD"）
 *   4. code（答案）存入 Redis：key = "captcha_codes:" + uuid，有效期 CAPTCHA_EXPIRATION 分钟
 *   5. BufferedImage → ImageIO.write() → byte[] → Base64 编码
 *   6. 返回 AjaxResult { uuid, img（Base64字符串）, captchaEnabled }
 *
 * checkCaptcha() 校验流程：
 *   1. 根据 uuid 从 Redis 取出 code
 *   2. 与用户输入做忽略大小写比较
 *   3. 一次性消费：校验后立即 deleteObject 从 Redis 删除（一码一用）
 *   4. 不匹配或已失效则抛出 CaptchaException
 *
 * 整个 service 方法签名 throws IOException, CaptchaException 暴露了其传统同步阻塞本质。
 * </pre>
 */
@AllArgsConstructor
@Component
public class ValidateCodeHandler implements HandlerFunction<ServerResponse> {

    private final ValidateCodeService validateCodeService;

    @Override
    public Mono<ServerResponse> handle(ServerRequest serverRequest) {
        AjaxResult ajax;
        try {
            ajax = validateCodeService.createCaptcha();
        } catch (CaptchaException | IOException e) {
            return Mono.error(e);
        }
        return ServerResponse.status(HttpStatus.OK).body(BodyInserters.fromValue(ajax));
    }
}
