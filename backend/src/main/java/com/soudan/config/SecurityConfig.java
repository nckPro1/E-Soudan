package com.soudan.config;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import com.soudan.auth.JwtAuthenticationFilter;

import jakarta.servlet.DispatcherType;

/**
 * Bảo mật stateless bằng JWT. Mặc định mọi endpoint cần đăng nhập; chỉ mở /auth/**, health và tài liệu OpenAPI.
 * Quyền chi tiết kiểm tra ở backend bằng {@code @PreAuthorize("@accessPolicy...")} trên controller/service.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

	@Bean
	PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthenticationFilter jwtFilter,
			RestAuthenticationEntryPoint entryPoint, RestAccessDeniedHandler deniedHandler) throws Exception {
		http
				.csrf(csrf -> csrf.disable())
				.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(auth -> auth
						// Lần gửi lại bất đồng bộ khi kết thúc luồng SSE (trợ lý AI streaming): request gốc đã được xác thực và
						// phân quyền; lần này chỉ để đóng phản hồi, không có JWT nên nếu không mở sẽ bị chặn và ghi lỗi thừa
						.dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
						.requestMatchers("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout").permitAll()
						.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
						// Thông tin tài khoản demo cho trang đăng nhập (chỉ có nội dung khi app.demo.enabled=true)
						.requestMatchers("/api/v1/demo/account", "/api/v1/public/info").permitAll()
						// Khách vào cuộc họp bằng link (không có tài khoản): chỉ lấy token khách, chủ trì vẫn phải duyệt ở phòng chờ
						.requestMatchers("/api/v1/public/meetings/**").permitAll()
						// Bắt tay WebSocket không mang được header Authorization; token được kiểm tra ở khung STOMP CONNECT
						.requestMatchers("/ws/**").permitAll()
						.requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
						.anyRequest().authenticated())
				.exceptionHandling(e -> e
						.authenticationEntryPoint(entryPoint)
						.accessDeniedHandler(deniedHandler))
				.addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
		return http.build();
	}

	/** JwtAuthenticationFilter là bean nên Boot tự đăng ký vào servlet; tắt đi vì nó đã nằm trong chuỗi Security. */
	@Bean
	FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration(JwtAuthenticationFilter filter) {
		FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
		registration.setEnabled(false);
		return registration;
	}
}
