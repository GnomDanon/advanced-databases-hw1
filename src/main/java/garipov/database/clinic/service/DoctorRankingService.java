package garipov.database.clinic.service;

import garipov.database.clinic.dto.response.DoctorRankResponse;
import garipov.database.clinic.entity.Doctor;
import garipov.database.clinic.repository.DoctorRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DoctorRankingService {

	private static final String KEY = "doctors:appointments";
	private static final String COUNTS = """
			SELECT d.id, COUNT(a.id) AS appointments
			FROM doctors d LEFT JOIN appointments a ON a.doctor_id = d.id
			""";

	private static final RowMapper<TypedTuple<String>> SCORE = (row, index) ->
			TypedTuple.of(row.getString("id"), row.getDouble("appointments"));

	private final StringRedisTemplate redis;
	private final JdbcTemplate jdbc;
	private final DoctorRepository doctors;

	@EventListener(ApplicationReadyEvent.class)
	public synchronized void rebuild() {
		var scores = jdbc.query(COUNTS + " GROUP BY d.id", SCORE);
		redis.delete(KEY);
		if (!scores.isEmpty()) {
			redis.opsForZSet().add(KEY, new HashSet<>(scores));
		}
	}

	// Пересчитываем итог после коммита, чтобы повторное событие не удвоило балл.
	@TransactionalEventListener
	public synchronized void refresh(DoctorRankingChanged event) {
		if (rebuildIfMissing()) {
			return;
		}
		var scores = jdbc.query(COUNTS + " WHERE d.id = ? GROUP BY d.id", SCORE, event.doctorId());
		if (scores.isEmpty()) {
			redis.opsForZSet().remove(KEY, event.doctorId().toString());
		} else {
			var score = scores.getFirst();
			redis.opsForZSet().add(KEY, score.getValue(), score.getScore());
		}
	}

	private synchronized boolean rebuildIfMissing() {
		if (redis.hasKey(KEY)) {
			return false;
		}
		rebuild();
		return true;
	}

	public List<DoctorRankResponse> top(int limit) {
		rebuildIfMissing();
		var scores = redis.opsForZSet().reverseRangeWithScores(KEY, 0, limit - 1L);
		if (scores.isEmpty()) {
			return List.of();
		}

		var ids = scores.stream().map(score -> Long.valueOf(score.getValue())).toList();
		var byId = doctors.findAllById(ids).stream()
				.collect(Collectors.toMap(Doctor::getId, Function.identity()));
		List<DoctorRankResponse> result = new ArrayList<>();
		for (var score : scores) {
			Doctor doctor = byId.get(Long.valueOf(score.getValue()));
			if (doctor != null) {
				result.add(DoctorRankResponse.from(doctor, result.size() + 1L, score.getScore().longValue()));
			}
		}
		return result;
	}

	public DoctorRankResponse rank(Long doctorId) {
		Doctor doctor = doctors.findById(doctorId)
				.orElseThrow(() -> new EntityNotFoundException("Doctor not found: " + doctorId));
		rebuildIfMissing();
		String member = doctorId.toString();
		Long rank = redis.opsForZSet().reverseRank(KEY, member);
		Double score = redis.opsForZSet().score(KEY, member);
		if (rank == null || score == null) {
			throw new EntityNotFoundException("Doctor not found in ranking: " + doctorId);
		}
		return DoctorRankResponse.from(doctor, rank + 1, score.longValue());
	}
}
