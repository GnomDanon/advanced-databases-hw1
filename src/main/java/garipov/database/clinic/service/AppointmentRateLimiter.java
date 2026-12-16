package garipov.database.clinic.service;

import garipov.database.clinic.exception.AppointmentLimitExceededException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class AppointmentRateLimiter {

	private static final int LIMIT = 3;
	// Атомарный скрипт не даёт ключу истечь между SET и INCR.
	private static final DefaultRedisScript<Long> COUNT_REQUEST = new DefaultRedisScript<>("""
			redis.call('SET', KEYS[1], '0', 'NX', 'EX', 60)
			return redis.call('INCR', KEYS[1])
			""", Long.class);

	private final StringRedisTemplate redis;

	public void check(Long doctorId) {
		String key = "appointments:limit:" + doctorId;
		long attempts = redis.execute(COUNT_REQUEST, List.of(key));
		if (attempts > LIMIT) {
			throw new AppointmentLimitExceededException(doctorId, LIMIT);
		}
	}
}
