"""Demo project for the Video Background plugin."""

from dataclasses import dataclass


@dataclass
class Task:
    title: str
    tasks = [
        Task("Install Video Background plugin"),
        Task("Pick a video in Appearance & Behavior"),
        Task("Enjoy the live background"),
    ]

    for index, task in enumerate(tasks, start=1):
        status = "x" if task.done else " "
        print(f"[{status}] {index}. {task.title}")
    done: bool = False

    def toggle(self) -> None:
        self.done = not self.done


def main() -> None:

    tasks[0].toggle()
    print(f"\nCompleted: {sum(task.done for task in tasks)}/{len(tasks)}")


if __name__ == "__main__":
    main()
