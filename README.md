# Guidance Counseling Appointment System (MSU-IIT)

A Java backend with an HTML/CSS/JavaScript interface for student counseling appointments. Java serves the interface locally and opens it in your browser. No external libraries are required; use **JDK 17+**.

## Run in VS Code
1. Open this project folder in VS Code.
2. In **Run and Debug**, select **Run Counseling System** and press **F5**.
3. Your browser opens the student portal at `http://127.0.0.1:8080/login.html`. Select **Sign up** to create an account.

## Run from the terminal (PowerShell, from this folder)
    New-Item -ItemType Directory -Force out
    javac -d out Main.java Appointment.java AppointmentList.java ScheduleCalendar.java Student.java UndoStack.java WaitQueue.java
    java -cp out Main
Java starts the local server and opens the login page in your default browser.

## Where the DSA is
| File | What |
|---|---|
| `ScheduleCalendar.java` | **Array** (calendar[32]) + **Binary Search** on sorted slots |
| `AppointmentList.java` | **Linked List** (insert/delete/traverse) + **Linear Search** + **Insertion Sort** |
| `WaitQueue.java` | **Queue** (FIFO waitlist per slot) |
| `UndoStack.java` | **Stack** (LIFO undo) |
| `Main.java` | Java entry point, local server, and appointment operations |
| `web/` | HTML pages, CSS design, JavaScript interface, and logo |

## Edit
- Counselor schedule: `ScheduleCalendar.java` (minutes from midnight, 810 = 1:30 PM)
- Form deadline: `DEADLINE_MS` in `Main.java`
- Visual design: `web/style.css`

Appointment and account data is kept in memory and resets when the app closes.
