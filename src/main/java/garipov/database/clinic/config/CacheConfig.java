package garipov.database.clinic.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import garipov.database.clinic.dto.response.DepartmentResponse;
import org.springframework.boot.autoconfigure.cache.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import java.time.Duration;
import java.util.List;

@Configuration
@EnableCaching
public class CacheConfig {

	@Bean
	RedisCacheManagerBuilderCustomizer departmentCache(ObjectMapper mapper) {
		var type = mapper.getTypeFactory().constructCollectionType(List.class, DepartmentResponse.class);
		var serializer = new Jackson2JsonRedisSerializer<List<DepartmentResponse>>(mapper, type);
		var config = RedisCacheConfiguration.defaultCacheConfig()
				.entryTtl(Duration.ofSeconds(60))
				.serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(serializer));
		return builder -> builder.transactionAware().withCacheConfiguration("departments", config);
	}
}
