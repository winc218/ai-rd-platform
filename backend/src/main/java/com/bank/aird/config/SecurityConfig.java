package com.bank.aird.config;

import com.bank.aird.security.JwtAuthFilter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.DelegatingAuthenticationEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.LinkedHashMap;
import java.util.List;

/**
 * Spring Security 配置：JWT 无状态鉴权 + RBAC。
 *
 * <p><b>一体化部署（单 Jar / 单镜像）的鉴权边界说明：</b>
 * 改造后前端静态资源（index.html、/assets/**、SPA 子路由）由同一个 Spring Boot 进程从
 * {@code classpath:/static/} 提供，与 API 同源同端口。因此鉴权边界必须从
 * 「除白名单外全部鉴权」收敛为「<b>只有 /api/** 需要鉴权，其余一律放行</b>」，
 * 否则未登录用户请求 {@code /}、{@code /index.html}、{@code /assets/xxx.js} 都会被 401，
 * 页面直接白屏（连登录页都打不开）。
 *
 * <p><b>为什么 anyRequest().permitAll() 不构成安全降级：</b>
 * <ol>
 *   <li>本项目所有业务接口（全部 Controller）均挂在 {@code /api/v1} 前缀下，已由
 *       {@code .requestMatchers("/api/**").authenticated()} 统一收口鉴权（含方法级
 *       {@code @PreAuthorize} RBAC 校验，见 {@code @EnableMethodSecurity}）；</li>
 *   <li>放行的只是前端静态资源（编译后的 HTML/JS/CSS）与 SPA 路由路径，这些内容随镜像公开分发，
 *       本身不含任何业务数据，也不提供数据访问能力；</li>
 *   <li>未匹配到控制器的 {@code /api/**} 请求在过滤器链阶段即被 401 拦截（鉴权先于 DispatcherServlet），
 *       不会因为静态资源处理器兜底而泄漏；</li>
 *   <li>webhook 白名单路径与改造前完全一致，仍依赖各自 Controller 内的 fail-closed token 校验，
 *       本次未做任何放宽。</li>
 * </ol>
 * 双容器（legacy，nginx 反代）模式下前端由 nginx 提供，该配置同样不影响行为：
 * 原先唯一"需要鉴权的非 API 路径"并不存在。
 *
 * <p><b>401 / 403 语义边界（P1-2）：</b>未认证（无 token、伪造 token、token 过期）一律返回
 * <b>401</b>（{@code authenticationEntryPoint}）；已认证但权限不足（{@code AccessDeniedException}）
 * 一律返回 <b>403</b>（过滤器链走 {@code accessDeniedHandler}，方法级 {@code @PreAuthorize}
 * 走 {@code GlobalExceptionHandler}）。两者不可混用：前端只在 401 时清 token 并跳登录页。
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter) {
        this.jwtAuthFilter = jwtAuthFilter;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // 【P0 安全】H2 控制台一律拒绝：一体化部署下 3000 端口对外反代到本进程，
                        // /h2-console 若放行等于把内存库控制台暴露给任何能访问该地址的人（可直连改数据）。
                        // 必须放在下面所有 permitAll 规则【之前】：Spring Security 按声明顺序【最先匹配优先】，
                        // 放到 anyRequest().permitAll() 之后即永久失效（这正是本次缺陷的成因）。
                        // 配合 spring.h2.console.enabled=false（application.yml / application-dev.yml）双保险：
                        // 即使有人临时改安全规则，控制台 servlet 也不存在，最多 404。
                        .requestMatchers("/h2-console/**").denyAll()
                        .requestMatchers("/api/v1/auth/login").permitAll()
                        // GitLab webhook 回调：仅放行 webhook 子路径（必要且最小，不放行整个 /api/v1/repos/**）。
                        // 豁免 JWT 后，访问控制完全依赖 GitLabWebhookController#verifyToken 的 fail-closed token 校验。
                        .requestMatchers("/api/v1/repos/*/webhook/**").permitAll()
                        // GitLab MR approval 回调（认领感知）：访问控制依赖 GitLabMrWebhookController 的 fail-closed token 校验。
                        .requestMatchers("/api/v1/webhooks/gitlab/**").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // 一体化部署的核心改动：只有 /api/** 需要鉴权（业务接口全部在该前缀下）
                        .requestMatchers("/api/**").authenticated()
                        // 其余路径（/、/index.html、/assets/**、SPA 子路由）为前端静态资源，放行；
                        // 安全论证见类注释（静态资源无数据敏感性，API 已由上一行收口）。
                        .anyRequest().permitAll())
                // 认证/授权失败响应的语义边界（P1-2）：
                //   ① 未认证（无 token / token 无效 / token 过期）→ 401，走 authenticationEntryPoint；
                //      不配置时 Spring Security 默认用 Http403ForbiddenEntryPoint，会把"未登录"错报成 403，
                //      导致前端 client.ts 的 401 分支（清 token + 跳登录）不触发，页面静默显示空数据。
                //   ② 已认证但 RBAC 不足（AccessDeniedException）→ 必须仍是 403，走 accessDeniedHandler；
                //      方法级 @PreAuthorize 抛出的 AccessDeniedException 由 GlobalExceptionHandler 处理（403），
                //      过滤器链层面的拒绝由下方 accessDeniedHandler 处理（403）。两者均不得变成 401，
                //      否则前端会把"无权限"误判为"登录失效"并清空 token。
                .exceptionHandling(ex -> ex
                        // H2 控制台已关闭：对【未携 token】的请求按「资源不存在」响应（404），
                        // 对已认证用户则由 accessDeniedHandler 返回 403（denyAll 命中）。
                        // 两者都在验收口径内（403 或 404），且都不泄露任何数据。
                        // 注意：不能用 defaultAuthenticationEntryPointFor —— 一旦显式调用
                        // authenticationEntryPoint(...)，ExceptionHandlingConfigurer 会整体忽略
                        // matcher 映射，全部请求都回落到默认入口（实测会退化成 401）。
                        .authenticationEntryPoint(entryPoint())
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                writeError(response, HttpServletResponse.SC_FORBIDDEN, "无权限执行该操作")))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                // 保留 sameOrigin 帧策略（不影响业务：前端不使用 iframe）；
                // H2 控制台已由上方 denyAll + spring.h2.console.enabled=false 彻底关闭，
                // 此处不再是「为了让控制台能嵌框架」而开的口子。
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()));
        return http.build();
    }

    /**
     * 认证入口点：按路径分派。
     *
     * <ul>
     *   <li>{@code /h2-console/**} → <b>404</b>：控制台已关闭（{@code spring.h2.console.enabled=false}），
     *       对匿名访问按「资源不存在」处理，不向外部暴露「这里有个需要登录的后台」；</li>
     *   <li>其余路径 → <b>401</b>：未登录/token 失效，前端据此清 token 并跳登录页。</li>
     * </ul>
     *
     * <p>为什么用 {@link DelegatingAuthenticationEntryPoint} 而不是
     * {@code defaultAuthenticationEntryPointFor}：后者注册的 matcher 映射只有在<b>没有</b>显式设置
     * {@code authenticationEntryPoint} 时才生效，两者同时存在时显式设置会整体覆盖映射（实测退化为 401）。</p>
     *
     * @return 分派式认证入口点
     */
    private static AuthenticationEntryPoint entryPoint() {
        LinkedHashMap<RequestMatcher, AuthenticationEntryPoint> mappings = new LinkedHashMap<>();
        mappings.put(new AntPathRequestMatcher("/h2-console/**"),
                (request, response, authException) ->
                        writeError(response, HttpServletResponse.SC_NOT_FOUND, "资源不存在"));
        DelegatingAuthenticationEntryPoint entryPoint = new DelegatingAuthenticationEntryPoint(mappings);
        entryPoint.setDefaultEntryPoint((request, response, authException) ->
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "未登录或登录已过期"));
        return entryPoint;
    }

    /**
     * 输出统一响应体 {@code {code, message, data}} 的失败响应（过滤器链内使用，发生在 DispatcherServlet 之前）。
     *
     * <p>此处不复用 {@code ApiResponse} 是为了避免 security 配置层依赖 common 包的序列化实现；
     * 结构与 {@link com.bank.aird.common.ApiResponse} 完全一致（code/message/data 三个字段），
     * 前端 {@code client.ts} 读取 {@code error.response.data.message} 的逻辑不受影响。
     *
     * @param response HTTP 响应
     * @param status   HTTP 状态码（401=未认证；403=已认证但无权限；404=访问已关闭的 H2 控制台）
     * @param message  提示信息
     * @throws java.io.IOException 写响应体失败
     */
    private static void writeError(HttpServletResponse response, int status, String message)
            throws java.io.IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":" + status + ",\"message\":\"" + message + "\",\"data\":null}");
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(List.of("*"));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
