package garipov.database.clinic.exception;

public class AppointmentLimitExceededException extends RuntimeException {

	public AppointmentLimitExceededException(Long doctorId, int limit) {
		super("К врачу с ID " + doctorId + " можно записаться не более " + limit
				+ " раз за 60 секунд. Повторите запрос через минуту.");
	}
}
