# Flashcards

Sistema de estudio por repetición espaciada (SM-2): el usuario repasa tarjetas organizadas en mazos, y el algoritmo decide cuándo volver a presentarle cada tarjeta.

## Estudio

**Deck (mazo)**:
Colección de **Cards** que un usuario estudia como unidad, con nombre único para ese usuario.
_Avoid_: carpeta, colección, set

**Card (tarjeta)**:
Unidad de estudio con un **Front** y un **Back**, perteneciente a un **Deck**.
_Avoid_: flashcard, ficha

**Front (frente)**:
Lado de la **Card** que muestra la pregunta durante el repaso; único por mazo.
_Avoid_: pregunta, prompt

**Back (dorso)**:
Lado de la **Card** con la respuesta, revelado tras el intento de recuerdo.
_Avoid_: respuesta, solución

## Repetición espaciada

**Review (repaso)**:
Evaluación del recuerdo de una **Card** con una **Quality** de 0 a 5; es la entrada del algoritmo SM-2.
_Avoid_: intento, respuesta de estudio

**Quality (calidad)**:
Puntuación 0-5 de un **Review**; por debajo de 3 se considera fallo, 3 o más acierto.
_Avoid_: nota, score

**Easiness Factor (EF)**:
Factor por tarjeta, mínimo 1.3, que adapta los intervalos de SM-2 al ritmo de recuerdo del usuario.
_Avoid_: dificultad, factor de memoria

**Interval (intervalo)**:
Días que faltan hasta la próxima aparición de la **Card**.
_Avoid_: plazo, periodo

**Repetition Count (repeticiones)**:
Repasos consecutivos con éxito desde el último fallo de la **Card**.
_Avoid_: racha, streak

**Next Review Date (próximo repaso)**:
Momento en que la **Card** vuelve a estar **Pending**, normalizado a la hora de **Start of Day** del usuario.
_Avoid_: fecha límite, due date

**Pending (pendiente)**:
**Card** cuyo **Next Review Date** ya pasó y espera ser repasada.
_Avoid_: vencida, atrasada

## Sesiones de estudio

**Session (sesión)**:
Conjunto de **Reviews** agrupadas en el tiempo; registra cuántas tarjetas se repasaron y la **Accuracy Rate**.
_Avoid_: ronda, bloque de estudio

**Session Threshold (umbral de sesión)**:
Minutos de inactividad que cierran una **Session** (5-360).
_Avoid_: timeout

**Start of Day (inicio del día)**:
Hora del día (0-23) que marca el comienzo del día contable del usuario para agrupar y normalizar.
_Avoid_: medianoche, día natural

**Accuracy Rate (tasa de acierto)**:
Fracción de **Reviews** de una **Session** con **Quality** de 3 o más.
_Avoid_: porcentaje de éxito, precisión

## Acceso por agente

**Agent (agente)**:
Software de IA controlado por el usuario que actúa sobre sus **Decks** y **Cards** a través del **MCP Server**.
_Avoid_: asistente, bot, cliente IA

**Agent Token (token de agente)**:
Credencial opaca, hasheada y revocable, propiedad del usuario (hasta 5 activas a la vez), con la que un **Agent** se autentica ante el **MCP Server**.
_Avoid_: PAT, token personal, clave

**MCP Server (servidor MCP)**:
Componente de la API que expone **Tools** a los **Agents** mediante el Model Context Protocol.
_Avoid_: gateway de IA, integración IA

**Tool (herramienta)**:
Operación (crear, listar, modificar o borrar **Decks**/**Cards**) que el **MCP Server** pone a disposición de un **Agent**.
_Avoid_: función, comando, skill
