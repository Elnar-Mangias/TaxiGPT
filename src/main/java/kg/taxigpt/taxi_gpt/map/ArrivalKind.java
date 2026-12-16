package kg.taxigpt.taxi_gpt.map;

/** Куда именно доехала машина. */
public enum ArrivalKind {
    PICKUP,       // точка отправления (клиент)
    STOP,         // промежуточная остановка
    DESTINATION   // точка назначения
}
