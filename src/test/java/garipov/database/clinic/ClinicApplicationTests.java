package garipov.database.clinic;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
		"spring.datasource.url=jdbc:postgresql://localhost:5432/clinic?currentSchema=clinic_lab2_test",
		"spring.datasource.hikari.connection-init-sql=CREATE SCHEMA IF NOT EXISTS clinic_lab2_test",
		"spring.jpa.hibernate.ddl-auto=create-drop",
		"spring.data.redis.database=15"
})
@AutoConfigureMockMvc
class ClinicApplicationTests {

	@Autowired MockMvc mvc;
	@Autowired ObjectMapper mapper;
	@Autowired StringRedisTemplate redis;

	@Test
	void cachesDepartmentDtosAndEvictsOnEveryWrite() throws Exception {
		String key = "departments::all";
		mvc.perform(get("/api/departments")).andExpect(status().isOk());
		long id = create("departments", """
				{"name":"Терапия","floor":1}
				""");
		assertThat(redis.hasKey(key)).isFalse();

		for (int i = 0; i < 2; i++) {
			mvc.perform(get("/api/departments"))
					.andExpect(jsonPath("$[?(@.name == 'Терапия')]").isNotEmpty());
		}
		assertThat(redis.getExpire(key)).isBetween(1L, 60L);
		assertThat(redis.opsForValue().get(key)).contains("Терапия").doesNotContain("doctors");

		mvc.perform(put("/api/departments/{id}", id).contentType(APPLICATION_JSON)
				.content("""
						{"name":"Кардиология","floor":2}
						""")).andExpect(status().isOk());
		assertThat(redis.hasKey(key)).isFalse();
		mvc.perform(get("/api/departments"))
				.andExpect(jsonPath("$[?(@.name == 'Кардиология')]").isNotEmpty());
		mvc.perform(delete("/api/departments/{id}", id)).andExpect(status().isNoContent());
		assertThat(redis.hasKey(key)).isFalse();
	}

	@Test
	void limitsEachDoctorAndRestoresCommittedScores() throws Exception {
		long department = create("departments", """
				{"name":"Хирургия","floor":3}
				""");
		long first = doctor("Анна", department);
		long second = doctor("Иван", department);
		long patient = create("patients", """
				{"firstName":"Нина","lastName":"Орлова","phone":"+79000000011","birthDate":"1990-02-01"}
				""");
		String key = "appointments:limit:" + first;
		redis.delete(key);
		redis.delete("appointments:limit:" + second);
		long appointment = create("appointments", booking(first, patient, 10));
		create("appointments", booking(first, patient, 11));
		create("appointments", booking(first, patient, 12));
		mvc.perform(post("/api/appointments").contentType(APPLICATION_JSON)
						.content(booking(first, patient, 13)))
				.andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.error").isNotEmpty());
		assertThat(redis.opsForValue().get(key)).isEqualTo("4");
		assertThat(redis.getExpire(key)).isBetween(1L, 60L);
		create("appointments", booking(second, patient, 14));

		mvc.perform(get("/api/doctors/ranking?limit=1"))
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].doctorId").value(first))
				.andExpect(jsonPath("$[0].appointments").value(3));
		mvc.perform(delete("/api/appointments/{id}", appointment)).andExpect(status().isNoContent());
		assertThat(redis.opsForZSet().score("doctors:appointments", Long.toString(first))).isEqualTo(2.0);
		redis.delete("doctors:appointments");
		mvc.perform(get("/api/doctors/{id}/rank", second))
				.andExpect(jsonPath("$.rank").value(2))
				.andExpect(jsonPath("$.appointments").value(1))
				.andExpect(jsonPath("$.firstName").value("Иван"));
		assertThat(redis.opsForZSet().score("doctors:appointments", Long.toString(first))).isEqualTo(2.0);
		mvc.perform(get("/api/doctors/ranking?limit=0")).andExpect(status().isBadRequest());
	}

	private long doctor(String name, long department) throws Exception {
		return create("doctors", """
				{"firstName":"%s","lastName":"Ким","specialization":"Хирург","experienceYears":5,"departmentId":%d}
				""".formatted(name, department));
	}

	private String booking(long doctor, long patient, int hour) {
		return """
				{"appointmentDate":"2030-01-01T%d:00:00","status":"SCHEDULED","doctorId":%d,"patientId":%d}
				""".formatted(hour, doctor, patient);
	}

	private long create(String resource, String json) throws Exception {
		var result = mvc.perform(post("/api/" + resource).contentType(APPLICATION_JSON).content(json))
				.andExpect(status().isCreated()).andReturn();
		return mapper.readTree(result.getResponse().getContentAsByteArray()).get("id").asLong();
	}
}
